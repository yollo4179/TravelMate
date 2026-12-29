"""세 쪽의 답을 장소와 이유만 남긴 같은 모양으로 바꾸고 질문마다 섞는다.

사용법: python -m Evaluation.tracks.plain_llm.blind <앱 answers.jsonl> <plain.jsonl> <web.jsonl> <출력 폴더>
blind.jsonl로 채점하고, key.json은 채점이 끝난 뒤에만 연다.
"""
import json
import random
import sys
from pathlib import Path
from typing import Any

SEED = 20261227
MOST = 3


def rows(path: str) -> list[dict[str, Any]]:
    return [json.loads(line) for line in Path(path).read_text(encoding="utf-8").splitlines()]


def app_places(row: dict[str, Any]) -> list[dict[str, Any]]:
    """화면에 먼저 보이는 순서로, 확인된 추천 다음에 조건이 딱 확인되지는 않은 구역을 센다."""
    result = (row["job"] or {}).get("result") or {}
    sections = (("CONFIRMED", result), ("PARTLY", result.get("partlyConfirmed") or {}))
    return [place for section, shown in sections for place in section_places(section, shown)][:MOST]


def section_places(section: str, shown: dict[str, Any]) -> list[dict[str, Any]]:
    lines = {note["placeId"]: note["lines"] for note in shown.get("placeNotes") or []}
    return [
        {"name": item["name"], "reason": " ".join(line["text"] for line in lines.get(item["placeId"], [])),
         "section": section, "kinds": [line["kind"] for line in lines.get(item["placeId"], [])], "placeId": item["placeId"]}
        for item in shown.get("items") or []
    ]


def llm_places(row: dict[str, Any]) -> list[dict[str, Any]]:
    text = "".join(part["text"] for item in row["response"]["output"] for part in item.get("content") or [] if part["type"] == "output_text")
    return json.loads(text)["places"][:MOST]


def main(app: str, plain: str, web: str, out: Path) -> None:
    sides = {
        "APP": {row["id"]: app_places(row) for row in rows(app)},
        "PLAIN": {row["id"]: llm_places(row) for row in rows(plain)},
        "WEB": {row["id"]: llm_places(row) for row in rows(web)},
    }
    shuffle, key, blind = random.Random(SEED), {}, []
    for question_id in sides["APP"]:
        answers = [(side, place) for side in sides for place in sides[side][question_id]]
        shuffle.shuffle(answers)
        for number, (side, place) in enumerate(answers, 1):
            key[f"{question_id}-{number}"] = {"side": side, **place}
            blind.append({"id": f"{question_id}-{number}", "name": place["name"], "reason": place["reason"]})
    out.mkdir(parents=True, exist_ok=True)
    (out / "key.json").write_text(json.dumps(key, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    (out / "blind.jsonl").write_text("".join(json.dumps(row, ensure_ascii=False) + "\n" for row in blind), encoding="utf-8", newline="\n")
    print(len(blind))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3], Path(sys.argv[4]))
