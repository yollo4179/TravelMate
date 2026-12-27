"""앱이 보낸 1차 판정 요청을 설정만 바꿔 다시 묻고, 답을 replay_proxy.py가 읽는 저장 파일로 남긴다.

사용법: python -m Evaluation.tracks.conversation.model_compare.judgment <고정 질문.jsonl> <앱이 보낸 요청.jsonl> <출력 폴더> <비용 한도> [설정@회차 ...]
회차를 주면 같은 설정을 그만큼 새로 부른다. 예: mini@1 luna-low@1 luna-low@2
"""
import json
import sys
from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
from pathlib import Path
from typing import Any

from Evaluation.tracks.search.fixed_search.replay_proxy import Output, append, stream_of, user_input

from .calls import LUNA, MINI, UNSENT, Ledger, ModelSetting, Stopped, api_key, call, digest

ROOT = Path(__file__).parents[4]
WORKERS = 4
SETTINGS = (
    ModelSetting("mini", "gpt-5.4-mini-2026-03-17", "none", MINI, 0.0),
    ModelSetting("luna-none", "gpt-6-luna", "none", LUNA, 0.0),
    ModelSetting("luna-low", "gpt-6-luna", "low", LUNA, UNSENT),
)


def requests_of(captured: Path, queries: list[dict[str, Any]]) -> dict[str, dict[str, Any]]:
    bodies = [row["body"] for row in map(json.loads, captured.read_text(encoding="utf-8").splitlines())]
    judged = {user_input(body)["message"]: body for body in bodies if body["text"]["format"]["name"] == Output.JUDGMENT}
    return {query["id"]: judged[query["query"]] for query in queries}


def checked(row: dict[str, Any], conditions: list[str] | None) -> dict[str, Any]:
    """고정한 조건이 있는 질문만 본다. 조건 문구를 빠뜨리거나 두 번 쓴 답은 앱 시험에서도 쓰지 못한다."""
    if conditions and "text" in row and sorted(json.loads(row["text"])["conditions"]) != sorted(conditions):
        return row | {"error": "고정한 조건과 다른 판정 답"}
    return row


def runs_of(names: list[str]) -> tuple[ModelSetting, ...]:
    """실행마다 이름을 달리해 답과 시간을 따로 남긴다."""
    if not names:
        return SETTINGS
    settings = {setting.name: setting for setting in SETTINGS}
    return tuple(replace(settings[name.split("@")[0]], name=name) for name in names)


def main() -> None:
    queries = [json.loads(line) for line in Path(sys.argv[1]).read_text(encoding="utf-8").splitlines()]
    bodies, out = requests_of(Path(sys.argv[2]), queries), Path(sys.argv[3])
    out.mkdir(parents=True)
    runs = runs_of(sys.argv[5:])
    ledger, key = Ledger(out.parent / "cost.jsonl", float(sys.argv[4])), api_key(ROOT)

    def ask(numbered: tuple[int, dict[str, Any]]) -> list[dict[str, Any]]:
        number, query = numbered
        # 시간이 한 설정에만 유리하지 않게 질문마다 부르는 순서를 돌린다.
        turn = number % len(runs)
        order = runs[turn:] + runs[:turn]
        rows = [{"id": query["id"], **call(key, setting, bodies[query["id"]], ledger, f"judgment {setting.name} {query['id']}")} for setting in order]
        return [checked(row, query.get("conditions")) for row in rows]

    with ThreadPoolExecutor(WORKERS) as pool:
        try:
            rows = [row for answered in pool.map(ask, enumerate(queries)) for row in answered]
        except Stopped as stopped:
            raise SystemExit(f"더 부르지 않고 멈춤: {stopped}")
    for row in rows:
        append(out / "calls.jsonl", row)
        if "error" not in row:
            body = bodies[row["id"]]
            append(out / f"answers-{row['setting']}.jsonl", {"key": digest(body), "message": user_input(body)["message"], "stream": stream_of(json.loads(row["text"]))})
    print(f"${ledger.total:.4f}", len(rows), "실패", [(row["setting"], row["id"], row["error"]) for row in rows if "error" in row])


if __name__ == "__main__":
    main()
