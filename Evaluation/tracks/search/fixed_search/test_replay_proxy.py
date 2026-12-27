"""실행: python -m pytest Evaluation/tracks/search/fixed_search"""
import json
from pathlib import Path

import pytest

from Evaluation.tracks.search.fixed_search.replay_proxy import Output, answer_of, completed_response, respond, responders, stream_of

QUERIES = Path(__file__).parents[3] / "datasets" / "experience-fixed-search-v1.0.0" / "queries.jsonl"
FIRST = json.loads(QUERIES.read_text(encoding="utf-8").splitlines()[0])


def body(output: str, places: list[str] | None = None) -> dict:
    return {
        "input": [{"content": json.dumps({"message": FIRST["query"], "places": places or []}, ensure_ascii=False)}],
        "text": {"format": {"name": output, "schema": {"properties": {}}}},
    }


def no_call(changed: dict) -> str:
    raise AssertionError("LLM을 부르면 안 된다")


def test_router_answer_is_the_frozen_one(tmp_path: Path) -> None:
    assert answer_of(respond(responders(QUERIES, tmp_path / "a"), body(Output.ROUTER), no_call)) == FIRST["router"]


def test_judgment_is_limited_to_frozen_conditions_and_reused_only_for_the_same_input(tmp_path: Path) -> None:
    sent = []

    def send(changed: dict) -> str:
        sent.append(changed)
        return stream_of({"conditions": FIRST["conditions"], "places": []})

    for places in ([], [], ["다른 장소"]):
        respond(responders(QUERIES, tmp_path / "a"), body(Output.JUDGMENT, places), send)
    assert len(sent) == 2
    assert sent[0]["text"]["format"]["schema"]["properties"]["conditions"]["items"]["enum"] == FIRST["conditions"]


def test_support_check_is_really_sent(tmp_path: Path) -> None:
    sent = body(Output.SUPPORT_CHECK)
    assert answer_of(respond(responders(QUERIES, tmp_path / "a"), sent, lambda changed: stream_of({"items": [], "sent": changed == sent}))) == {"items": [], "sent": True}


def test_an_answer_that_was_not_streamed_is_read_too() -> None:
    response = completed_response(stream_of({"title": "초안"}))
    assert completed_response(json.dumps(response)) == response


def test_section_answers_are_reused_only_for_the_same_input(tmp_path: Path) -> None:
    for output in (Output.CONDITION_LEVELS, Output.OPPOSING_EVIDENCE):
        assert answer_of(respond(responders(QUERIES, tmp_path / "a"), body(output), lambda changed: stream_of({"first": True}))) == {"first": True}
        assert answer_of(respond(responders(QUERIES, tmp_path / "a"), body(output), no_call)) == {"first": True}
        assert answer_of(respond(responders(QUERIES, tmp_path / "a"), body(output, ["다른 장소"]), lambda changed: stream_of({}))) == {}


def test_changed_condition_and_unknown_output_fail(tmp_path: Path) -> None:
    registry = responders(QUERIES, tmp_path / "a")
    with pytest.raises(ValueError):
        respond(registry, body(Output.JUDGMENT), lambda changed: stream_of({"conditions": ["다른 조건"], "places": []}))
    with pytest.raises(ValueError):
        respond(registry, body("draft_plan_v1"), no_call)


def test_a_new_question_is_really_asked_once_and_then_replayed(tmp_path: Path) -> None:
    queries = tmp_path / "queries.jsonl"
    queries.write_text(json.dumps({"query": FIRST["query"]}), encoding="utf-8")
    for output in (Output.ROUTER, Output.JUDGMENT):
        asked = body(output)
        assert answer_of(respond(responders(queries, tmp_path / "a"), asked, lambda changed: stream_of({"conditions": ["새 조건"]}))) == {"conditions": ["새 조건"]}
        assert answer_of(respond(responders(queries, tmp_path / "a"), asked, no_call)) == {"conditions": ["새 조건"]}
