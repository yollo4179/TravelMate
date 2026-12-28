"""질문을 앱에 차례로 보내고, 앱이 되물으면 미리 정한 시험용 값을 주어 추천까지 돌린다. 추천이 없으면 앱이 내놓은 단추도 차례로 누른다. 모두 남긴다.

사용법: APP_USER=... APP_PASSWORD=... python ask_through.py <queries.jsonl> <results.jsonl> <test-answers.json> [되풀이 횟수]
"""
import json
import os
import sys
import time
from pathlib import Path
from typing import Any

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "fixed_search"))
import ask as app  # noqa: E402

REPEAT = "REPEAT"
NEED_LOCATION = "NEED_LOCATION"
# "범위 넓혀서 찾기"는 반경, 구에서 전체로, 다음 후보 가운데 앱이 내놓은 하나다.
WIDER = "WIDER"
WIDER_USES = {"WHOLE_REGION", "NEXT_CANDIDATES"}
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


def asked_for(step: Row) -> list[str]:
    """앱이 되물은 것이나 고를 수 있는 단추, 누르는 차례대로. 추천이나 "없다"는 답으로 끝났으면 비어 있다."""
    if step["job"] is None:
        return ["QUESTION"]
    result = result_of(step)
    guide = result.get("location") or {}
    if guide.get("status") == NEED_LOCATION:
        return [NEED_LOCATION]
    # 추천이 이미 나왔으면 넓히지 않아도 끝까지 돈 것이다.
    if result.get("items"):
        return []
    options = [option["use"] for option in result.get("nextSearches") or []]
    wider = WIDER if guide.get("widerRadiusMeters") or set(options) & WIDER_USES else None
    return [button for button in (wider, *(use for use in options if use not in WIDER_USES)) if button]


def ask(message: str, answers: Row, token: str) -> list[Row]:
    """되물은 것과 단추는 종류마다 한 번만 답하거나 누른다."""
    steps = [send(message, [], None, token)]
    given: Row = {}
    done: set[str] = set()
    while wanted := next((each for each in asked_for(steps[-1]) if each not in done), None):
        done.add(wanted)
        steps[-1]["asked"] = wanted
        if wanted == "QUESTION":
            history = [{"role": "USER", "text": message}, {"role": "ASSISTANT", "text": steps[-1]["turn"]["message"]}]
            steps.append(send(answers[wanted], history, None, token))
            continue
        result = result_of(steps[-1])
        use = REPEAT
        if wanted == NEED_LOCATION:
            given["current"] = {key: answers[NEED_LOCATION][key] for key in ("latitude", "longitude")}
        elif wanted == WIDER and (radius := (result.get("location") or {}).get("widerRadiusMeters")):
            given["radiusMeters"] = radius
        else:
            uses = WIDER_USES if wanted == WIDER else {wanted}
            use = next(option["use"] for option in result["nextSearches"] if option["use"] in uses)
        steps[-1]["pressed"] = use
        previous = {"jobId": steps[-1]["turn"]["data"]["jobId"], "use": use}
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
