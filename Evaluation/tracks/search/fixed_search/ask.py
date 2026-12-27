"""고정한 질문을 앱에 차례로 보내고 답을 모은다. 이미 답이 있는 질문은 건너뛴다.

사용법: APP_USER=... APP_PASSWORD=... python ask.py <queries.jsonl> <results.jsonl>
"""
import json
import os
import sys
import time
import urllib.request
import uuid
from enum import StrEnum
from pathlib import Path
from typing import Any

SERVER = "http://localhost:8080/api/"
JOB = "RECOMMENDATION_JOB"


class JobStatus(StrEnum):
    SUCCEEDED = "SUCCEEDED"
    FAILED = "FAILED"


def call(path: str, body: dict[str, Any] | None = None, token: str | None = None) -> dict[str, Any]:
    headers = {"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(SERVER + path, json.dumps(body).encode() if body else None, headers)
    with urllib.request.urlopen(request, timeout=120) as response:
        return json.load(response)


def finished(job_id: str, token: str) -> dict[str, Any]:
    while (job := call(f"v1/recommendation-jobs/{job_id}", token=token))["status"] not in set(JobStatus):
        time.sleep(0.5)
    return job


def ask(question: dict[str, Any], token: str) -> dict[str, Any]:
    region = question["region"] if "region" in question else question["router"]["requested_region"]
    turn = call("v1/conversation/turns", {"message": question["query"], "history": [], "searchContext": {"region": region}}, token)
    # 검색으로 보내지 않은 것도 결과다. 나머지 질문까지 멈추지 않게 받은 답의 종류만 적는다.
    job = finished(turn["data"]["jobId"], token) if turn["type"] == JOB else {"status": turn["type"]}
    return {"id": question["id"], "v": question["set"], "query": question["query"], "ms": 0, "turn": turn, "job": job}


def main() -> None:
    questions = [json.loads(line) for line in Path(sys.argv[1]).read_text(encoding="utf-8").splitlines()]
    results = Path(sys.argv[2])
    answered = {json.loads(line)["id"] for line in results.read_text(encoding="utf-8").splitlines()} if results.exists() else set()
    token = call("auth/login", {"userId": os.environ["APP_USER"], "password": os.environ["APP_PASSWORD"]})["accessToken"]
    for question in (question for question in questions if question["id"] not in answered):
        row = ask(question, token)
        with results.open("a", encoding="utf-8", newline="\n") as file:
            file.write(json.dumps(row, ensure_ascii=False) + "\n")
        print(row["id"], row["job"]["status"], len((row["job"].get("result") or {}).get("items") or []), flush=True)


if __name__ == "__main__":
    main()
