"""몸 상태 질문의 추천과 근거를 펼쳐 채점표로 만든다. 채점표에는 후기 원문이 들어가므로 커밋하지 않는다.

사용법: python -X utf8 body_condition.py <실행 폴더> <채점표 파일>
"""
import json
import sys
from pathlib import Path
from typing import Any

BODY_CONDITION = "body_condition_v2"
JUDGMENT = "recommendation_judgment_v1"


def rows(path: Path) -> list[dict[str, Any]]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]


def reasons(section: dict[str, Any], notes: str) -> list[str]:
    said = {note["placeId"]: note["lines"] for note in section.get(notes) or []}
    return [f"  - {item['placeId']} {item['name']}: " + " / ".join(f"{line['kind']} {line['text']}" for line in said.get(item["placeId"], []))
            for item in section.get("items") or []]


def user_inputs(folder: Path, output: str) -> dict[str, dict[str, Any]]:
    """질문마다 그 종류로 보낸 마지막 입력."""
    bodies = [row["body"] for row in rows(folder / "llm-inputs.jsonl") if "text" in row["body"]]
    sent = [json.loads(body["input"][-1]["content"]) for body in bodies if body["text"]["format"]["name"] == output]
    return {content["message"]: content for content in sent}


def described(row: dict[str, Any], judged: dict[str, dict[str, Any]]) -> str:
    result = row["job"].get("result") or {}
    partly = result.get("partlyConfirmed") or {}
    judgment = judged.get(row["query"])
    lines = [f"## {row['id']} {row['query']}", f"- 검색: {row['job']['status']} · {judgment['searchQuery'] if judgment else '판정 없음'}",
             f"- 말: {' '.join(cut['text'] for cut in result.get('dialogue') or [])}",
             f"- 확인된 추천 {len(result.get('items') or [])}", *reasons(result, "placeNotes"),
             f"- 확인되지는 않은 곳 {len(partly.get('items') or [])}", *reasons(partly, "notes")]
    return "\n".join(lines)


def main() -> None:
    folder, sheet = Path(sys.argv[1]), Path(sys.argv[2])
    judged = user_inputs(folder, JUDGMENT)
    sheet.write_text("\n\n".join(described(row, judged) for row in rows(folder / "results.jsonl")) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
