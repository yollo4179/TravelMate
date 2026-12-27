"""배포 설정으로 띄운 앱에 정해 둔 요청을 보내 답과 시간을 모으고, 시험 좌표가 어디에 남았는지 찾는다.

사용법 (저장소 루트에서)
  python -m Evaluation.tracks.search.app_check.release_check proxy <출력 폴더> <비용 한도($)>
  APP_USER=... APP_PASSWORD=... python -m Evaluation.tracks.search.app_check.release_check ask <questions.jsonl> <출력 폴더>
  python -m Evaluation.tracks.search.app_check.release_check find <questions.jsonl> <찾을 파일>...
"""
import json
import os
import re
import sys
import time
from collections import Counter
from collections.abc import Iterator
from http.server import ThreadingHTTPServer
from pathlib import Path
from typing import Any

from Evaluation.tracks.search.fixed_search import ask as app
from Evaluation.tracks.search.fixed_search.replay_proxy import PORT, Ledger, Send, handler

POLL_SECONDS = 0.2
SHORTEST_DECIMALS = 4
JOB_PATHS = {app.JOB: "v1/recommendation-jobs/", "PLANNING_JOB": "v1/planning-jobs/"}
RUNNING = {"PENDING", "QUEUED", "RUNNING"}


class PassThrough:
    """답을 고정하지 않고 모두 실제 LLM에 보낸다. 비용 한도와 요청 기록만 프록시가 맡는다."""

    def is_applicable(self, output: str) -> bool:
        return True

    def execute(self, body: dict[str, Any], send: Send) -> str:
        return send(body)


def rows_of(path: Path) -> list[dict[str, Any]]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]


def early(job: dict[str, Any]) -> list[str]:
    """작업이 끝나기 전에 화면에 먼저 나온 것. CARDS는 카드만, CONFIRMED는 이유까지 붙은 확인된 추천이다."""
    preview = job.get("preview") or {}
    return [step for step, ready in (("CARDS", preview.get("items")), ("CONFIRMED", preview.get("answer"))) if ready]


def ask_all(questions: Path, out: Path) -> None:
    token = app.call("auth/login", {"userId": os.environ["APP_USER"], "password": os.environ["APP_PASSWORD"]})["accessToken"]
    for question in rows_of(questions):
        started = time.perf_counter()
        turn = app.call("v1/conversation/turns", question["request"], token)
        replied = time.perf_counter()
        job = None
        shown: dict[str, float] = {}
        if turn["type"] in JOB_PATHS:
            while (job := app.call(JOB_PATHS[turn["type"]] + turn["data"]["jobId"], token=token))["status"] in RUNNING:
                for step in early(job):
                    shown.setdefault(step, round(time.perf_counter() - started, 2))
                time.sleep(POLL_SECONDS)
        row = {
            "id": question["id"],
            "kind": question["kind"],
            "replySeconds": round(replied - started, 2),
            "seconds": round(time.perf_counter() - started, 2),
            "shownSeconds": shown,
            "turn": turn,
            "job": job,
        }
        with (out / "answers.jsonl").open("a", encoding="utf-8", newline="\n") as file:
            file.write(json.dumps(row, ensure_ascii=False) + "\n")
        print(row["id"], turn["type"], (job or {}).get("status"), row["replySeconds"], shown, row["seconds"], flush=True)


def numbers(value: Any) -> Iterator[float]:
    if isinstance(value, float):
        yield value
    elif isinstance(value, dict):
        yield from (number for item in value.values() for number in numbers(item))
    elif isinstance(value, list):
        yield from (number for item in value for number in numbers(item))


def shortened(number: float) -> set[str]:
    """소수 여섯 자리 원래 값과, 넷째 자리까지 버리거나 반올림한 값."""
    text = f"{number:.6f}"
    decimals = len(text.split(".")[1])
    cut = {text[: len(text) - drop] for drop in range(decimals - SHORTEST_DECIMALS + 1)}
    return cut | {f"{number:.{places}f}" for places in range(SHORTEST_DECIMALS, decimals + 1)}


def find(questions: Path, files: list[Path]) -> None:
    owners = {text: row["id"] for row in rows_of(questions) for number in numbers(row["request"]) for text in shortened(number)}
    pattern = re.compile("|".join(map(re.escape, sorted(owners, key=len, reverse=True))))
    for file in files:
        found = Counter((owners[match], match) for match in pattern.findall(file.read_text(encoding="utf-8", errors="replace")))
        print(file.name, dict(found) or "없음")


def main() -> None:
    mode, first = sys.argv[1], Path(sys.argv[2])
    if mode == "find":
        return find(first, [Path(name) for name in sys.argv[3:]])
    if mode == "ask":
        out = Path(sys.argv[3])
        out.mkdir(parents=True, exist_ok=True)
        app.SERVER = os.environ.get("APP_URL", app.SERVER)
        return ask_all(first, out)
    first.mkdir(parents=True, exist_ok=True)
    ledger = Ledger(first / "llm-cost.jsonl", float(sys.argv[3]))
    ThreadingHTTPServer(("127.0.0.1", PORT), handler([PassThrough()], ledger, first / "llm-inputs.jsonl")).serve_forever()


if __name__ == "__main__":
    main()
