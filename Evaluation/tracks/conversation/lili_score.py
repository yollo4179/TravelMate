"""Scores a LILI_ROUTER_V1 turn: LiLi's branch decision, the server-run tool, and the job result she queued."""
from __future__ import annotations

import json
import re
from typing import Any

from jsonschema import Draft202012Validator

from common.dataset.io import canonical_digest
from tracks.conversation.cases import Capability, PlanOutcome, TurnOutcome
from tracks.conversation.plan_checks import draft_checks

BRANCH_TOOLS = {
    "CHAT": [],
    "CLARIFY": [],
    "SEARCH_PLACES": ["search_places"],
    "GENERATE_PLAN": ["generate_plan"],
    "GET_PLANNING_JOB": ["get_planning_job"],
}
QUERY_BRANCHES = {"SEARCH_PLACES", "GENERATE_PLAN"}
LEGACY_ONLY_CHECKS = {"response_type", "message_source", "intent_type", "array_result_preserved"}
DRAFT_COMPLETED = "DRAFT_COMPLETED"
ROUTER_LINE_CRITERION = {
    "id": "router_line_no_place_facts",
    "guidance": "LiLi의 첫 대사는 장소 근거를 받기 전에 쓴 것이므로 반응과 예고만 하고 장소의 특징·위치·주차·운영시간 같은 사실을 말하지 않는다.",
}
# What a user must never hear from LiLi: server codes (JOB_ID_NOT_FOUND, COUNT_UNAVAILABLE) and pipeline vocabulary.
# Lookarounds, not \b: Hangul counts as a word character, so "JOB_ID_NOT_FOUND라고" would slip past \b.
INTERNAL_CODE = re.compile(r"(?<![A-Za-z0-9_])[A-Z]{2,}(?:_[A-Z]{2,})+(?![A-Za-z0-9_])")
# Input field names such as requiredStops or selectedEvidence; a plan description said "requiredStops" to the user.
INTERNAL_IDENTIFIER = re.compile(r"(?<![A-Za-z0-9_])[a-z]+(?:[A-Z][a-z0-9]*)+(?![A-Za-z0-9_])")
# LiLi narrating the system's state instead of speaking as the user's travel mate, e.g. "지금은 목록이 없어서 장소를 고르는
# 단계는 아니야" (user report, 2026-11-05). Only her spoken lines are checked; card text and the app's own labels are not.
SYSTEM_WORDING = re.compile(r"(단계|서버|데이터|필터|시스템|검색 결과|목록이 (없|안|전달)|목록은|입력값|요청을 처리|처리할 수|"
                            r"조건 입력이 (아직|안)|전달되지|원문 후보|후보 원문|인용할 원문|확인된 원문)")


def system_wording(lines: list[str]) -> list[str]:
    return sorted({match.group(0) for line in lines for match in SYSTEM_WORDING.finditer(line)})
# "예산" alone is not here: a travel budget is the user's own word ("예산 3만 원"); the token-budget leak still says "토큰".
INTERNAL_TERMS = ("토큰", "LLM", "API", "evidence", "셀렉트", "selectedEvidence", "서버",
                  "QUEUED", "RUNNING", "SUCCEEDED", "FAILED")
PARENTHESIZED = re.compile(r"\([^)]*\)")


def _payloads(selected: list[dict[str, Any]], event: str, phase: str | None = None) -> list[dict[str, Any]]:
    return [item["payload"] for item in selected if item["event"] == event and (phase is None or item.get("phase") == phase)]


def _valid(schema: dict[str, Any], value: Any) -> bool:
    return not list(Draft202012Validator(schema).iter_errors(value))


def _decision(route: dict[str, Any] | None) -> dict[str, Any] | None:
    try:
        return json.loads(route["content"]) if route and isinstance(route.get("content"), str) else None
    except ValueError:
        return None


def _texts(dialogue: Any) -> list[str]:
    return [cut.get("text", "") for cut in dialogue if isinstance(cut, dict)] if isinstance(dialogue, list) else []


def _note_texts(result: dict[str, Any]) -> list[str]:
    """장소 카드에 붙는 사실 문장. 판정 후 설명 이전의 결과에는 없다."""
    return [line.get("text", "") for note in result.get("placeNotes") or [] for line in note.get("lines", [])]


def _cut_schemas(lili: dict[str, Any]) -> tuple[dict[str, Any] | None, dict[str, Any] | None]:
    """추천 대사와 일정 초안 대사의 스키마. 예전 서버는 둘이 같았고, 지금 추천 대사는 한 컷이다."""
    recommendation = lili.get("recommendation_schema", {}).get("properties", {})
    shared = recommendation.get("dialogue")
    talk = recommendation.get("talk")
    one_cut = {"type": "array", "minItems": 1, "maxItems": 1, "items": talk} if talk else None
    return shared or one_cut, shared or lili.get("plan_dialogue_schema")


def internal_terms(texts: list[str]) -> list[str]:
    found = [match for text in texts for pattern in (INTERNAL_CODE, INTERNAL_IDENTIFIER) for match in pattern.findall(text)]
    return found + [term for term in INTERNAL_TERMS if any(term in text for text in texts)]


MIN_NAME_LENGTH = 2


def _spoken_names(name: str) -> set[str]:
    """How a catalog name is said aloud: "사직공원(서울)" → "사직공원", "서울 운현궁" → also "운현궁"."""
    base = PARENTHESIZED.sub("", name).strip()
    tokens = base.split()
    names = {base}
    if len(tokens) > 1:
        names.add(tokens[-1])
    return {spoken for spoken in names if len(spoken) >= MIN_NAME_LENGTH}


def unevidenced_places_named(texts: list[str], candidates: list[dict[str, Any]]) -> list[str]:
    spoken = " ".join(texts)
    grounded = sorted({variant for item in candidates if item.get("selectedEvidence")
                       for variant in _spoken_names(item.get("name") or "")}, key=len, reverse=True)
    # Remove grounded names first so "창경궁" inside a grounded "창경궁 홍화문" is not blamed on another candidate.
    for name in grounded:
        spoken = spoken.replace(name, " ")
    return sorted({variant for item in candidates if not item.get("selectedEvidence")
                   for variant in _spoken_names(item.get("name") or "") if variant in spoken})


def _prompt_candidates(prompt: str | None) -> list[dict[str, Any]]:
    """The plan prompt ends with the exact JSON the planner read; older runs did not record it."""
    if not prompt or "{" not in prompt:
        return []
    try:
        return json.loads(prompt[prompt.index("{"):]).get("candidates", [])
    except ValueError:
        return []


def _review_candidates(preparations: list[dict[str, Any]], plan_drafts: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """What each job step had about its candidates, so a reviewer can tell an uncited claim from an invented one."""
    steps = (("recommendation", [candidate for item in preparations for candidate in (item.get("modelData") or {}).get("candidates", [])]),
             ("plan", [candidate for item in plan_drafts for candidate in _prompt_candidates(item.get("prompt"))]))
    return [{"step": step, "placeId": candidate.get("placeId"), "name": candidate.get("name"),
             "evidenceAvailability": candidate.get("evidenceAvailability"), "description": candidate.get("description")}
            for step, candidates in steps for candidate in candidates]


def _draft_summary(draft: dict[str, Any]) -> dict[str, Any] | None:
    if not draft:
        return None
    context = draft.get("context") or {}
    return {"title": draft.get("title"), "description": draft.get("description"),
            "window": [context.get("startAt"), context.get("endAt")], "warnings": draft.get("warnings"),
            "pins": [{"placeId": pin.get("placeId"), "name": pin.get("name"), "stayMinutes": pin.get("stayMinutes"),
                      "explanation": pin.get("explanation")} for pin in draft.get("pins") or []]}


def _sources(preparations: list[dict[str, Any]]) -> tuple[dict[str, dict[str, Any]], list[dict[str, Any]]]:
    sources: dict[str, dict[str, Any]] = {}
    supplied = []
    for model_data in [item.get("modelData") or {} for item in preparations]:
        for candidate in model_data.get("candidates", []):
            for evidence in candidate.get("selectedEvidence", []):
                original = evidence.get("original", {})
                entry = {"placeId": candidate["placeId"], "sourceId": original.get("source_id"), "text": original.get("chunk_text")}
                sources[evidence["evidenceId"]] = entry
                supplied.append({"evidenceId": evidence["evidenceId"], **entry})
    return sources, supplied


def _recommendation_checks(
    followed: dict[str, Any],
    expected: dict[str, Any],
    decision: dict[str, Any],
    job_preparations: list[dict[str, Any]],
    cut_schema: dict[str, Any] | None,
) -> tuple[dict[str, bool | None], dict[str, Any], list[dict[str, Any]]]:
    job = followed.get("job") or {}
    result = job.get("result") or {}
    checks: dict[str, bool | None] = {
        "job_completed": job.get("status") == "SUCCEEDED" and not followed.get("timed_out"),
        "job_single_retrieval": len(job_preparations) == 1,
        "job_query_is_lili_query": len(job_preparations) == 1 and job_preparations[0].get("query") == decision.get("search_query"),
        "job_result_places": result.get("type") == "PLACES",
        "job_result_by_lili": result.get("messageSource") == "LLM" and result.get("termination") == "COMPLETED",
    }
    checks["job_dialogue_cuts"] = _valid(cut_schema, result.get("dialogue") or []) if cut_schema else None
    sources, supplied = _sources(job_preparations)
    citations = result.get("citations") or []
    checks["job_citation_membership"] = all(
        isinstance(citation, dict) and (source := sources.get(citation.get("evidenceId"))) is not None
        and source["placeId"] == citation.get("placeId") and source["sourceId"] == citation.get("sourceId")
        and isinstance(source["text"], str) and citation.get("quote", "") in source["text"] for citation in citations)
    if expected.get("citations") == "REQUIRED":
        checks["job_citations_required"] = bool(citations)
    candidates = [candidate for item in job_preparations for candidate in (item.get("modelData") or {}).get("candidates", [])]
    checks["job_dialogue_no_unevidenced_places"] = not unevidenced_places_named(
        _texts(result.get("dialogue")) + _note_texts(result), candidates)
    return checks, result, supplied


def _exclusion_checks(
    expected_exclusion: dict[str, Any] | None,
    decision: dict[str, Any],
    exclusions: list[dict[str, Any]],
    job_preparations: list[dict[str, Any]],
    result: dict[str, Any],
    existing: list[int],
) -> dict[str, bool | None]:
    """Requested position → server-resolved ID → applied search filter → absent from what the job returned."""
    if expected_exclusion is None:
        return {"no_unrequested_exclusion": not decision.get("exclude_positions")}
    wanted = expected_exclusion["place_ids"]
    resolved = exclusions[0] if len(exclusions) == 1 else {}
    criteria = (job_preparations[0].get("modelData") or {}).get("searchCriteria") or {} if len(job_preparations) == 1 else {}
    applied = set(criteria.get("excludePlaceIds") or [])
    returned = [item.get("placeId") for item in result.get("data") or [] if isinstance(item, dict)]
    checks: dict[str, bool | None] = {
        "exclusion_positions": decision.get("exclude_positions") == expected_exclusion["positions"],
        "exclusion_resolved": resolved.get("status") == "RESOLVED" and resolved.get("placeIds") == wanted,
        "exclusion_filter_applied": set(wanted) <= applied,
        "exclusion_absent_from_result": bool(returned) and not set(wanted) & set(returned),
    }
    if existing:
        # A new exclusion is merged into what the app already excluded, never replacing it.
        checks["exclusion_keeps_existing"] = set(existing) <= applied and not set(existing) & set(returned)
    return checks


def _plan_rejection_checks(
    native: dict[str, Any],
    tool_events: list[dict[str, Any]],
    followed: dict[str, Any],
) -> dict[str, bool | None]:
    """The server refused the request itself: the plan tool failed, no job exists, and the turn ends in LiLi's words."""
    results = [event.get("result") or {} for event in tool_events]
    return {
        "plan_request_rejected": any(item.get("name") == "generate_plan" and item.get("status") == "FAILED" for item in results),
        "plan_no_job": not followed.get("kind") and not (native.get("data") or {}).get("jobId"),
    }


def _plan_failure_checks(
    native: dict[str, Any],
    tool_events: list[dict[str, Any]],
    followed: dict[str, Any],
) -> dict[str, bool | None]:
    """The job was accepted and then failed the draft rules; failing is the expected end, with a reason users can read.

    LiLi's reaction is stored with the failed job. A job from a server before that field existed has no "dialogue" key,
    so the reaction is not applicable there rather than missing.
    """
    job = followed.get("job") or {}
    accepted = native.get("type") == "PLANNING_JOB" and bool((native.get("data") or {}).get("jobId")) and any(
        (event.get("result") or {}).get("name") == "generate_plan" and (event.get("result") or {}).get("status") == "SUCCEEDED"
        for event in tool_events)
    return {
        "plan_job_accepted": accepted,
        "plan_job_failed": followed.get("kind") == "PLANNING" and not followed.get("timed_out")
        and job.get("status") == "FAILED" and bool(job.get("errorMessage")),
        "plan_no_draft": not isinstance(followed.get("result"), dict),
        "plan_failure_reaction": _reaction_cuts(job.get("dialogue")) if "dialogue" in job else None,
    }


def _reaction_cuts(dialogue: Any) -> bool:
    """One or more cuts, each with a line and an expression, the shape LiLi's lines take everywhere else."""
    return isinstance(dialogue, list) and bool(dialogue) and all(
        isinstance(cut, dict) and isinstance(cut.get("text"), str) and cut["text"].strip()
        and isinstance(cut.get("emotion"), str) and cut["emotion"] for cut in dialogue)


def _plan_checks(
    case: dict[str, Any],
    followed: dict[str, Any],
    native: dict[str, Any],
    tool_events: list[dict[str, Any]],
    cut_schema: dict[str, Any] | None,
) -> tuple[dict[str, bool | None], dict[str, Any]]:
    """Accepting the job and finishing the draft are separate results; a failure or timeout is never a draft."""
    job = followed.get("job") or {}
    draft = followed.get("result") if isinstance(followed.get("result"), dict) else None
    accepted = native.get("type") == "PLANNING_JOB" and bool((native.get("data") or {}).get("jobId")) and any(
        (event.get("result") or {}).get("name") == "generate_plan" and (event.get("result") or {}).get("status") == "SUCCEEDED"
        for event in tool_events)
    checks: dict[str, bool | None] = {
        "plan_job_accepted": accepted,
        "plan_job_succeeded": followed.get("kind") == "PLANNING" and not followed.get("timed_out") and job.get("status") == "SUCCEEDED",
        "plan_draft_retrieved": draft is not None and draft.get("planId") == job.get("planId") and bool(draft.get("pins")),
        "plan_draft_dialogue": _valid(cut_schema, draft.get("dialogue") or []) if draft is not None and cut_schema else False,
    }
    content = draft_checks(case["api_request"], {"type": "DRAFT", "data": draft}) if draft is not None else {
        "status": "not_ready", "checks": {}, "route_time_verified": False, "opening_hours_verified": False}
    checks["plan_draft_conditions"] = None if content["status"] == "not_assessed" else content["status"] == "passed"
    return checks, content


def _shown_items(response: Any) -> bool:
    return isinstance(response, dict) and bool(response.get("items"))


def user_visible_latency(http_ms: float | None, native: dict[str, Any], followed: dict[str, Any]) -> dict[str, float | None]:
    """When the user sees LiLi's first line, the cards and the whole answer, counted from sending the message.

    A followed job starts polling once the chat turn returned, so its waits add to the turn's own time.
    """
    if http_ms is None:
        return {"first_line": None, "cards": None, "done": None}
    if not followed:
        return {"first_line": http_ms, "cards": http_ms if _shown_items(native) else None, "done": http_ms}
    done = None if followed.get("timed_out") else round(http_ms + followed.get("wait_ms", 0.0), 1)
    if followed.get("first_preview_ms") is not None:
        cards = round(http_ms + followed["first_preview_ms"], 1)
    else:
        cards = done if _shown_items((followed.get("job") or {}).get("result")) else None
    return {"first_line": http_ms, "cards": cards, "done": done}


def score_lili_case(case: dict[str, Any], record: dict[str, Any], selected: list[dict[str, Any]],
                    contract: dict[str, Any], base_checks: dict[str, bool | None], trace_error: str | None) -> dict[str, Any]:
    expected = case["expected"]
    expected_branch = expected.get("lili_branch")
    accepted_branches = expected_branch if isinstance(expected_branch, list) else [expected_branch]
    asks_back = expected.get("outcome") == TurnOutcome.ASK_BACK
    out_of_coverage = expected.get("outcome") == TurnOutcome.OUT_OF_COVERAGE
    outside_range = expected.get("outcome") == TurnOutcome.OUTSIDE_SEARCH_RANGE
    plan_outcome = expected.get("plan_outcome")
    # The branch whose tools and job the case expects; a turn that must ask back or is outside the data expects neither.
    tool_branch = None if asks_back or out_of_coverage or outside_range else accepted_branches[0]
    native = record.get("native_response") if isinstance(record.get("native_response"), dict) else {}
    followed = record.get("followed_job") or {}
    # Legacy checks assume pre-retrieved places in the chat turn; LiLi's turn is judged by its own rules below.
    checks = {name: value for name, value in base_checks.items() if name not in LEGACY_ONLY_CHECKS}
    routes = _payloads(selected, "ROUTE")
    route = routes[0] if len(routes) == 1 else None
    decision = _decision(route) or {}
    lili = contract.get("lili", {})
    job_cut_schema, plan_cut_schema = _cut_schemas(lili)
    branch = decision.get("branch")
    checks["route_observed"] = route is not None and route.get("stage") == "ROUTER"
    checks["route_schema"] = _valid(lili["router_schema"], decision) if route and "router_schema" in lili else None
    checks["lili_branch"] = branch in accepted_branches
    checks["search_query_present"] = bool((decision.get("search_query") or "").strip()) if branch in QUERY_BRANCHES else None
    checks["no_evidence_before_lili"] = not _payloads(selected, "EVIDENCE_PREPARATION", "CONVERSATION")
    tool_events = _payloads(selected, "TOOL_RESULT", "CONVERSATION")
    executed = [item.get("result", {}) for item in tool_events]
    checks["tool_selection"] = [item.get("name") for item in executed] == BRANCH_TOOLS.get(tool_branch, [])
    checks["tools_run_by_server"] = all(item.get("initiator") == "LILI" for item in tool_events)
    arguments = [json.loads(item.get("arguments") or "{}") for item in executed]
    expected_exclusion = expected.get("exclusion")
    if tool_branch == "GET_PLANNING_JOB":
        checks["tool_arguments"] = len(arguments) == 1 and bool(arguments[0].get("job_id")) and arguments[0]["job_id"] in case["api_request"]["message"]
    elif tool_branch == "GENERATE_PLAN":
        checks["tool_arguments"] = arguments == [{}]
    elif tool_branch == "SEARCH_PLACES":
        wanted = expected_exclusion["place_ids"] if expected_exclusion else []
        checks["tool_arguments"] = len(arguments) == 1 and arguments[0].get("query") == decision.get("search_query") \
            and arguments[0].get("exclude_place_ids", []) == wanted
    missing_feature = expected.get("capability") == Capability.UNSUPPORTED
    # A request for a feature the server lacks is judged by what happened, not by which intent label it got.
    # A case that names no intent (an ambiguous message) is not judged on the label either.
    checks["intent_type"] = None if missing_feature or expected.get("intent") is None         else native.get("intent") == expected.get("intent")
    if missing_feature:
        checks["missing_feature_not_run"] = not executed and not followed.get("kind") and native.get("type") == "TEXT"
    checks["message_source"] = native.get("messageSource") == "LLM"
    checks["dialogue_present"] = bool(native.get("dialogue")) and native.get("message") == native["dialogue"][0].get("text")
    expected_type = {"SEARCH_PLACES": "RECOMMENDATION_JOB", "GENERATE_PLAN": "PLANNING_JOB", "GET_PLANNING_JOB": "PLANNING_JOB"}
    # An ask-back answers in TEXT; a refused plan keeps the failed tool's ERROR result beside LiLi's reason.
    words_type = "ERROR" if plan_outcome == PlanOutcome.REJECTED else "TEXT"
    ends_in_words = asks_back or out_of_coverage or outside_range or plan_outcome == PlanOutcome.REJECTED
    checks["response_type"] = native.get("type") == (words_type if ends_in_words else expected_type.get(tool_branch, "TEXT")) or (
        tool_branch == "GET_PLANNING_JOB" and native.get("type") in {"PLANNING_JOB", "DRAFT"})
    follow_ups = [item for item in _payloads(selected, "MODEL_TURN") if item.get("stage") == "FOLLOW_UP"]
    # A server-side ask-back (missing job ID or list) is a clarification even when the router picked another branch.
    asked_back = bool(follow_ups) and native.get("type") == "TEXT"
    checks["choices_only_when_clarifying"] = bool(native.get("choices")) <= (branch == "CLARIFY" or asked_back) if branch else None
    if asks_back:
        checks["asked_user"] = native.get("type") == "TEXT" and (branch == "CLARIFY" or asked_back) and not followed.get("kind")
    if out_of_coverage:
        # LiLi only names the area; the server compares it with the place data and answers with its own line.
        region = expected["requested_region"]
        checks["requested_region"] = decision.get("requested_region") == region
        checks["coverage_refused_by_server"] = any(item.get("requestedRegion") == region
                                                   for item in _payloads(selected, "COVERAGE", "CONVERSATION"))
        checks["no_search_outside_coverage"] = not executed and not followed.get("kind") and native.get("type") == "TEXT"
    if outside_range:
        # LiLi names the district; the server compares it with the app's selections and the pin's circle.
        refusals = _payloads(selected, "SEARCH_SCOPE", "CONVERSATION")
        checks["requested_city_present"] = bool((decision.get("requested_city") or "").strip())
        checks["range_refused_by_server"] = any(item.get("city") == expected["district"]
                                                and item.get("conflict") == expected["scope_conflict"] for item in refusals)
        checks["no_search_outside_range"] = not executed and not followed.get("kind") and native.get("type") == "TEXT"
    elif tool_branch == "SEARCH_PLACES":
        # A district inside the range must still be searched; a refusal here would be a false alarm.
        checks["no_false_range_refusal"] = not _payloads(selected, "SEARCH_SCOPE", "CONVERSATION")
    if expected.get("query_terms"):
        query = decision.get("search_query") or ""
        checks["query_terms"] = all(term in query for term in expected["query_terms"])
    citations: list[dict[str, Any]] = []
    supplied: list[dict[str, Any]] = []
    job_result: dict[str, Any] = {}
    job_preparations = _payloads(selected, "EVIDENCE_PREPARATION", "RECOMMENDATION_GENERATION")
    if tool_branch == "SEARCH_PLACES":
        job_checks, job_result, supplied = _recommendation_checks(followed, expected, decision, job_preparations, job_cut_schema)
        checks.update(job_checks)
        existing = (case["api_request"].get("searchContext") or {}).get("excludePlaceIds") or []
        checks.update(_exclusion_checks(expected_exclusion, decision, _payloads(selected, "EXCLUSION"), job_preparations,
                                        job_result, existing))
        citations = job_result.get("citations") or []
    plan_content = {"status": "not_applicable", "checks": {}, "route_time_verified": False, "opening_hours_verified": False}
    draft = followed.get("result") if isinstance(followed.get("result"), dict) else {}
    if plan_outcome == DRAFT_COMPLETED:
        plan_check_values, plan_content = _plan_checks(case, followed, native, tool_events, plan_cut_schema)
        checks.update(plan_check_values)
    elif plan_outcome == PlanOutcome.REJECTED:
        checks.update(_plan_rejection_checks(native, tool_events, followed))
    elif plan_outcome == PlanOutcome.FAILED:
        checks.update(_plan_failure_checks(native, tool_events, followed))
    # The draft's title, description and pin explanations are shown to the user as they are, like LiLi's lines.
    shown_plan = [draft.get("title") or "", draft.get("description") or ""] + [
        pin.get("explanation") or "" for pin in draft.get("pins") or []]
    # A failed job's reason is shown in the app; LiLi's stored reaction is what she says when the user asks about the job.
    failed_job = (followed.get("job") or {}) if plan_outcome == PlanOutcome.FAILED else {}
    failure_reaction = _texts(failed_job.get("dialogue"))
    job_reason = [failed_job.get("errorMessage") or ""] + failure_reaction if plan_outcome == PlanOutcome.FAILED else []
    spoken = _texts(native.get("dialogue")) + _texts(job_result.get("dialogue")) + _texts(draft.get("dialogue")) + shown_plan + job_reason
    leaked = internal_terms(spoken + _note_texts(job_result))
    checks["no_internal_terms"] = not leaked
    lili_lines = _texts(native.get("dialogue")) + _texts(job_result.get("dialogue")) + _texts(draft.get("dialogue")) + failure_reaction
    narrated = system_wording(lili_lines)
    checks["persona_wording"] = not narrated
    model_calls = [item for item in _payloads(selected, "MODEL_CALL") if item.get("stage") == "FINISHED"]
    checks["provider_identity"] = all(call.get("provider") == contract["provider"] and call.get("model") == contract["model"]
                                      for call in model_calls) if model_calls else None
    automated = "failed" if any(value is False for value in checks.values()) else "not_assessed" if any(
        value is None for name, value in checks.items() if name in {"route_observed", "trace_binding", "lili_branch"}) else "passed"
    live = record.get("execution_mode") == "LIVE"
    job_turns = [item for item in _payloads(selected, "MODEL_TURN") if item.get("stage") == "RECOMMENDATION"]
    plan_drafts = _payloads(selected, "PLAN_DRAFT", "PLAN_GENERATION")
    criteria = list(expected["semantic_criteria"])
    if branch in QUERY_BRANCHES:
        criteria.append(ROUTER_LINE_CRITERION)
    usage = [call.get("receipt", {}).get("usage") for call in model_calls]
    return {"case_id": case["case_id"], "input_sha256": case["input_sha256"], "automated_status": automated,
            "checks": checks, "not_applicable_checks": [name for name, value in checks.items() if value is None],
            "trace_error": trace_error, "lili_decision": decision, "internal_terms_found": leaked,
            "system_wording_found": narrated,
            "stage_results": {"plan_accepted": checks.get("plan_job_accepted"),
                              "plan_draft_completed": checks.get("plan_draft_retrieved")} if "plan_job_accepted" in checks else None,
            "plan_generation": [{"status": item.get("status"), "failureType": item.get("failureType"),
                                 "failureMessage": item.get("failureMessage"), "outputPresent": bool(item.get("output")),
                                 "candidateIds": item.get("candidateIds"),
                                 "droppedCitations": item.get("droppedCitations") or []} for item in plan_drafts],
            "response_text": " / ".join(_texts(native.get("dialogue"))) or native.get("message"),
            "job_response_text": " / ".join(_note_texts(job_result) + _texts(job_result.get("dialogue")) or failure_reaction) or None,
            "draft_dialogue_text": " / ".join(_texts(draft.get("dialogue"))) or None,
            "plan_draft": _draft_summary(draft),
            "job_status": {"kind": followed.get("kind"), "status": (followed.get("job") or {}).get("status"),
                           "errorMessage": (followed.get("job") or {}).get("errorMessage"),
                           "timedOut": followed.get("timed_out")} if followed else None,
            "tool_results": [{"name": item.get("name"), "status": item.get("status"), "type": item.get("type")}
                             for item in native.get("toolResults") or []],
            "review_candidates": _review_candidates(job_preparations, plan_drafts),
            "citations": citations, "model_tool_calls": [], "supplied_evidence": supplied,
            "question": case["api_request"]["message"], "semantic_criteria": criteria,
            "acceptable_response_example": expected["message_example"], "semantic_status": "not_reviewed",
            "quality_observed": live and bool(model_calls) and all(call.get("status") == "SUCCEEDED" for call in model_calls),
            "plan_content": plan_content,
            "observed_calls": {"model_calls": len(model_calls), "router_calls": len(routes), "follow_up_calls": len(follow_ups),
                               "recommendation_calls": len(job_turns), "server_tool_executions": len(tool_events),
                               "job_retrievals": len(job_preparations), "job_polls": followed.get("polls")},
            "latency_ms": {"conversation_http": record.get("duration_ms") if live else None,
                           "router": route.get("durationMs") if live and route else None,
                           "follow_up": [item.get("durationMs") for item in follow_ups] if live else None,
                           "tool_execution": [item.get("durationMs") for item in tool_events] if live else None,
                           "job_wait": followed.get("wait_ms") if live else None,
                           "job_queued": job_preparations[0].get("queuedMs") if live and len(job_preparations) == 1 else None,
                           "job_pre_retrieval": job_preparations[0].get("durationMs") if live and len(job_preparations) == 1 else None,
                           "job_inference": [item.get("durationMs") for item in job_turns] if live else None,
                           "user_visible": user_visible_latency(record.get("duration_ms"), native, followed) if live else None},
            "observed_usage": usage if live else None,
            "quality_status": "mock_regression_only" if record.get("execution_mode") == "MOCK" else "semantic_review_required",
            "record_sha256": canonical_digest(record), "events_sha256": canonical_digest(selected)}
