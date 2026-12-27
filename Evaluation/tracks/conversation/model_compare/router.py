"""라우터까지만 돌려 모델과 프롬프트를 비교한다.

사용법: python -m Evaluation.tracks.conversation.model_compare.router <질문.jsonl> <앱이 보낸 요청.jsonl> <출력 폴더> <비용 한도> <회차> [설정 이름 ...]
"""
import copy
import json
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from typing import Any

from .calls import LUNA, MINI, Ledger, ModelSetting, Stopped, api_key, call, digest

HERE = Path(__file__).parent
ROOT = HERE.parents[3]
SEARCH = "SEARCH_PLACES"
WORKERS = 4
MODELS = (
    ModelSetting("mini", "gpt-5.4-mini-2026-03-17", "none", MINI),
    ModelSetting("luna", "gpt-6-luna", "none", LUNA),
)
PROMPTS = ("current", "principle")


def principled(system: str) -> str:
    # 앱이 보내는 프롬프트의 줄바꿈은 파일을 받은 PC에 따라 다르다. 원래 것을 따라야 바뀐 문장만 달라진다.
    newline = "\r\n" if "\r\n" in system else "\n"
    for change in json.loads((HERE / "router-principle.json").read_text(encoding="utf-8")):
        old, new = (change[side].replace("\n", newline) for side in ("old", "new"))
        if system.count(old) != 1:
            raise ValueError(f"프롬프트에서 바꿀 곳을 하나로 정할 수 없음: {old[:40]}")
        system = system.replace(old, new)
    return system


def request_for(captured: dict[str, Any], prompt: str, query: str) -> dict[str, Any]:
    body = copy.deepcopy(captured)
    user = json.loads(body["input"][-1]["content"]) | {"message": query}
    body["input"][-1]["content"] = json.dumps(user, ensure_ascii=False, separators=(",", ":"))
    if prompt == "principle":
        body["input"][0]["content"] = principled(body["input"][0]["content"])
    return body


def branch_of(row: dict[str, Any]) -> str:
    """서버와 같이, 검색할 문장이 없는 검색 답은 쓸 수 없는 답으로 본다."""
    if "text" not in row:
        return "FAILED"
    try:
        answer = json.loads(row["text"])
    except ValueError:
        return "FAILED"
    if answer["branch"] == SEARCH and not (answer["search_query"] or "").strip():
        return "FAILED"
    return answer["branch"]


def counts(rows: list[dict[str, Any]]) -> tuple[int, int, int]:
    """장소를 바라는 말을 검색으로 보낸 수, 추천이 아닌 말을 검색으로 보낸 수, 실패 수"""
    return (
        sum(row["expected"] == "SEARCH" and row["branch"] == SEARCH for row in rows),
        sum(row["expected"] == "OTHER" and row["branch"] == SEARCH for row in rows),
        sum(row["branch"] == "FAILED" for row in rows),
    )


def run(name: str, questions: list[dict[str, Any]], captured: dict[str, Any], out: Path, ledger: Ledger, key: str, rounds: range) -> None:
    model_name, prompt = name.split("-")
    setting = next(model for model in MODELS if model.name == model_name)

    def ask(question: dict[str, Any], number: int) -> dict[str, Any]:
        body = request_for(captured, prompt, question["query"])
        answer = call(key, setting, body, ledger, f"router {name} {number} {question['id']}")
        row = {"name": name, "round": number, **question, "systemSha256": digest(body["input"][0]["content"]), **answer}
        return row | {"branch": branch_of(row)}

    path = out / f"{name}.jsonl"
    if path.exists():
        raise SystemExit(f"이미 있는 결과: {path}")
    with ThreadPoolExecutor(WORKERS) as pool, path.open("a", encoding="utf-8", newline="\n") as file:
        for number in rounds:
            rows = []
            # 첫 요청을 먼저 보내 나머지가 저장된 앞부분을 싸게 읽게 한다.
            for row in [ask(questions[0], number), *pool.map(lambda question: ask(question, number), questions[1:])]:
                rows.append(row)
                file.write(json.dumps(row, ensure_ascii=False) + "\n")
            print(name, number, "검색으로 보냄 {} 잘못 검색 {} 실패 {}".format(*counts(rows)), f"${ledger.total:.4f}", flush=True)


def main() -> None:
    questions_path, captured_path, out, limit, rounds = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]), float(sys.argv[4]), int(sys.argv[5])
    names = sys.argv[6:] or [f"{model.name}-{prompt}" for prompt in PROMPTS for model in MODELS]
    out.mkdir(parents=True, exist_ok=True)
    questions = [json.loads(line) for line in questions_path.read_text(encoding="utf-8").splitlines()]
    captured = next(
        row["body"] for row in map(json.loads, captured_path.open(encoding="utf-8")) if row["body"]["text"]["format"]["name"] == "lili_router_v1"
    )
    ledger, key = Ledger(out.parent / "cost.jsonl", limit), api_key(ROOT)
    with ThreadPoolExecutor(len(names)) as pool:
        runs = [pool.submit(run, name, questions, captured, out, ledger, key, range(1, rounds + 1)) for name in names]
        try:
            [each.result() for each in runs]
        except Stopped as stopped:
            raise SystemExit(f"더 부르지 않고 멈춤: {stopped}")


if __name__ == "__main__":
    main()
