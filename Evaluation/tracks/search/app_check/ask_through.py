"""질문을 앱에 차례로 보내고, 앱이 되물으면 미리 정한 시험용 값을 주어 추천까지 돌린다. 되물은 것도 모두 남긴다.

사용법: APP_USER=... APP_PASSWORD=... python ask_through.py <queries.jsonl> <results.jsonl> <test-answers.json> [되풀이 횟수]
"""
import json
import os
import sys
import time
from collections.abc import Callable
from pathlib import Path
from typing import Any

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "fixed_search"))
import ask as app  # noqa: E402

REPEAT = "REPEAT"
NEED_LOCATION = "NEED_LOCATION"
Row = dict[str, Any]


def send(message: str, history: list[Row], location: Row | None, token: str) -> Row:
    started = time.perf_counter()
    body: Row = {"message": message, "history": history, "searchContext": {"region": "서울"}}
    if location:
        body["location"] = location
    turn = app.call("v1/conversation/turns", body, token)
    job = app.finished(turn["data"]["jobId"], token) if turn["type"] == app.JOB else None
    return {"message": message, "turn": turn, "job": job, "seconds": round(time.perf_counter() - started, 2)}


def result_of(step: Row) -> Row:
    return (step["job"] or {}).get("result") or {}


def asked_for(step: Row) -> str | None:
    """앱이 되물은 것. 추천이나 "없다"는 답으로 끝났으면 None이다."""
    if step["job"] is None:
        return "QUESTION"
    result = result_of(step)
    guide = result.get("location") or {}
    if guide.get("status") == NEED_LOCATION:
        return NEED_LOCATION
    # 추천이 이미 나왔으면 넓히지 않아도 끝까지 돈 것이다.
    return "WIDER" if guide.get("widerRadiusMeters") and not result.get("items") else None


def ask(message: str, answers: Row, token: str) -> list[Row]:
    steps = [send(message, [], None, token)]
    given: Row = {}
    replies: dict[str, Callable[[Row], Row]] = {
        NEED_LOCATION: lambda step: {"current": {key: answers[NEED_LOCATION][key] for key in ("latitude", "longitude")}},
        "WIDER": lambda step: {"radiusMeters": result_of(step)["location"]["widerRadiusMeters"]},
    }
    done: set[str] = set()
    while (wanted := asked_for(steps[-1])) and wanted not in done:
        done.add(wanted)
        steps[-1]["asked"] = wanted
        if wanted == "QUESTION":
            history = [{"role": "USER", "text": message}, {"role": "ASSISTANT", "text": steps[-1]["turn"]["message"]}]
            steps.append(send(answers[wanted], history, None, token))
            continue
        given |= replies[wanted](steps[-1])
        previous = {"jobId": steps[-1]["turn"]["data"]["jobId"], "use": REPEAT}
        steps.append(send(message, [], {**given, "previous": previous}, token))
    return steps


def main() -> None:
    questions = [json.loads(line) for line in Path(sys.argv[1]).read_text(encoding="utf-8").splitlines()]
    answers = json.loads(Path(sys.argv[3]).read_text(encoding="utf-8"))
    token = app.call("auth/login", {"userId": os.environ["APP_USER"], "password": os.environ["APP_PASSWORD"]})["accessToken"]
    for run in range(int(sys.argv[4]) if len(sys.argv) > 4 else 1):
        for question in questions:
            steps = ask(question["query"], answers, token)
            with Path(sys.argv[2]).open("a", encoding="utf-8", newline="\n") as file:
                file.write(json.dumps({"id": question["id"], "run": run + 1, "query": question["query"], "steps": steps}, ensure_ascii=False) + "\n")
            print(question["id"], run + 1, [step.get("asked") for step in steps], [item["name"] for item in result_of(steps[-1]).get("items") or []], flush=True)


if __name__ == "__main__":
    main()
