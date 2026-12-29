"""라우터 프롬프트를 앱에 넣기 전과 뒤에 같은 말을 앱에 보내, 고른 갈래와 위치·일정 결과가 그대로인지 비교한다.

사용법
  python -m Evaluation.tracks.conversation.model_compare.app_turns proxy <출력 폴더> <비용 한도> <판정 답 저장 파일>
  APP_USER=... APP_PASSWORD=... python -m Evaluation.tracks.conversation.model_compare.app_turns ask <출력 폴더>
  python -m Evaluation.tracks.conversation.model_compare.app_turns compare <전 폴더> <뒤 폴더>
"""
import json
import os
import sys
from http.server import ThreadingHTTPServer
from pathlib import Path
from typing import Any

from Evaluation.tracks.search.fixed_search import ask as app
from Evaluation.tracks.search.fixed_search.replay_proxy import (
    NO_EXPLANATION,
    PORT,
    FixedAnswer,
    FixedConditionJudgment,
    Ledger,
    LimitReached,
    Output,
    RealAnswer,
    Responder,
    SavedAnswers,
    Send,
    answer_of,
    append,
    handler,
    user_input,
)

DATASETS = Path(__file__).parents[3] / "datasets"
PLAN_BRANCHES = ("GENERATE_PLAN", "GET_PLANNING_JOB")
PLAN_WORDS = ("일정", "코스", "오전 10시")
OWNED_JOB = "${owned_job_id}"
LOCATION_FACTS = ("type", "label", "radiusMeters", "walkMinutes")


class Refused:
    """라우터와 상관없는 일정 초안 본문은 만들지 않는다."""

    def is_applicable(self, output: str) -> bool:
        return output not in {*Output, "lili_reply_v1"}

    def execute(self, body: dict[str, Any], send: Send) -> str:
        raise LimitReached


class RecordedRouter:
    """실제로 묻고, 고른 답을 질문과 함께 남긴다."""

    def __init__(self, path: Path) -> None:
        self.path = path

    def is_applicable(self, output: str) -> bool:
        return output == Output.ROUTER

    def execute(self, body: dict[str, Any], send: Send) -> str:
        stream = send(body)
        append(self.path, {"message": user_input(body)["message"], "system": body["input"][0]["content"], "answer": answer_of(stream)})
        return stream


def registry(out: Path, saved: Path) -> list[Responder]:
    return [
        RecordedRouter(out / "router.jsonl"),
        RealAnswer(frozenset({Output.LOCATION, "lili_reply_v1"})),
        FixedConditionJudgment({}, SavedAnswers(saved)),
        FixedAnswer(Output.EXPLANATION, lambda user: NO_EXPLANATION),
        Refused(),
    ]


def location_turns() -> list[dict[str, Any]]:
    rows = map(json.loads, (DATASETS / "location-v1.0.0/questions.jsonl").read_text(encoding="utf-8").splitlines())
    return [{"id": row["id"], "expected": row["expected"], "request": location_request(row)} for row in rows]


def location_request(row: dict[str, Any]) -> dict[str, Any]:
    current, selected = row["request"]["current_location"], row["request"]["selected_place"]
    location = {
        "current": {"latitude": current["lat"], "longitude": current["lon"]} if current else None,
        "selectedPlaceId": selected["place_id"] if selected else None,
    }
    return {"message": row["query"], "history": [], "searchContext": row["filters"], "location": location}


def is_plan(case: dict[str, Any]) -> bool:
    request = case.get("api_request") or {}
    return bool(
        request.get("planningRequest")
        or case["expected"].get("lili_branch") in PLAN_BRANCHES
        or any(word in request.get("message", "") for word in PLAN_WORDS)
    )


def plan_turns() -> list[dict[str, Any]]:
    files = sorted(DATASETS.glob("conversation-smoke-v3*/cases.json"))
    cases = [case for file in files for case in json.loads(file.read_text(encoding="utf-8"))["cases"] if case.get("expected") and is_plan(case)]
    # 작업 번호로 묻는 말은 앞에서 만든 작업이 있어야 한다.
    ordered = sorted(cases, key=lambda case: OWNED_JOB in case["api_request"]["message"])
    return [{"id": case["case_id"], "expected": case["expected"], "request": case["api_request"]} for case in ordered]


def ask_all(out: Path) -> None:
    token = app.call("auth/login", {"userId": os.environ["APP_USER"], "password": os.environ["APP_PASSWORD"]})["accessToken"]
    owned = ""
    for turn in [*location_turns(), *plan_turns()]:
        request = turn["request"] | {"message": turn["request"]["message"].replace(OWNED_JOB, owned)}
        answer = app.call("v1/conversation/turns", request, token)
        owned = answer["data"]["jobId"] if answer["type"] == "PLANNING_JOB" and not owned else owned
        job = app.finished(answer["data"]["jobId"], token) if answer["type"] == app.JOB else None
        row = {"id": turn["id"], "message": turn["request"]["message"], "sent": request["message"], "expected": turn["expected"], "turn": answer, "job": job}
        append(out / "turns.jsonl", row)
        print(turn["id"], answer["type"], (job or {}).get("status"), flush=True)


def seen(out: Path) -> dict[str, dict[str, Any]]:
    """질문마다 라우터가 고른 것과, 서버가 적용한 위치와 추천한 곳."""
    routed = {row["message"]: row["answer"] for row in map(json.loads, (out / "router.jsonl").read_text(encoding="utf-8").splitlines())}
    rows = map(json.loads, (out / "turns.jsonl").read_text(encoding="utf-8").splitlines())
    return {row["id"]: view(row, routed[row["sent"]]) for row in rows}


def view(row: dict[str, Any], routed: dict[str, Any]) -> dict[str, Any]:
    result = (row["job"] or {}).get("result") or {}
    guide = result.get("location") or row["turn"].get("location") or {}
    applied = guide.get("applied") or {}
    return {
        "message": row["message"],
        "branch": routed["branch"],
        "intent": routed["intent"],
        "region": routed["requested_region"],
        "city": routed["requested_city"],
        "exclude": routed["exclude_positions"],
        "type": row["turn"]["type"],
        "status": guide.get("status"),
        "applied": {name: applied.get(name) for name in LOCATION_FACTS} if applied else None,
        "places": [item["name"] for item in result.get("items") or []],
        "query": routed["search_query"],
        "said": routed["message"],
    }


def differences(before: dict[str, dict[str, Any]], after: dict[str, dict[str, Any]]) -> dict[str, dict[str, tuple[Any, Any]]]:
    if before.keys() != after.keys():
        raise ValueError(f"두 실행의 질문이 다릅니다: {sorted(before.keys() ^ after.keys())}")
    changed = {
        key: {name: (before[key][name], after[key][name]) for name in before[key] if name != "said" and before[key][name] != after[key][name]}
        for key in before
    }
    return {key: values for key, values in changed.items() if values}


def main() -> None:
    mode, out = sys.argv[1], Path(sys.argv[2])
    if mode == "compare":
        before, after = seen(out), seen(Path(sys.argv[3]))
        print(json.dumps({"after": after, "changed": differences(before, after)}, ensure_ascii=False, indent=1))
        return
    out.mkdir(parents=True, exist_ok=True)
    if mode == "ask":
        ask_all(out)
        return
    ledger = Ledger(out / "llm-cost.jsonl", float(sys.argv[3]))
    ThreadingHTTPServer(("127.0.0.1", PORT), handler(registry(out, Path(sys.argv[4])), ledger, out / "llm-inputs.jsonl")).serve_forever()


if __name__ == "__main__":
    main()
