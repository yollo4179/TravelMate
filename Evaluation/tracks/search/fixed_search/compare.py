"""같은 고정 질문으로 돌린 두 실행을 비교한다: 추천 곳 수 구간, 빠지고 들어온 장소.

사용법: python compare.py <앞 results.jsonl> <뒤 results.jsonl>
"""
import json
import sys
from collections import Counter
from enum import StrEnum
from pathlib import Path

FULL = 3


class Band(StrEnum):
    FULL = "3곳"
    SOME = "1~2곳"
    NONE = "0곳"


def band(count: int) -> Band:
    if count >= FULL:
        return Band.FULL
    return Band.SOME if count else Band.NONE


def recommended(results: Path) -> dict[str, dict[int, str]]:
    """실패한 질문이 0곳으로 섞이면 비교가 틀어지므로 여기서 멈춘다."""
    rows = [json.loads(line) for line in results.read_text(encoding="utf-8").splitlines()]
    if failed := [row["id"] for row in rows if row["job"]["status"] != "SUCCEEDED"]:
        raise ValueError(f"답을 받지 못한 질문이 있습니다: {failed}")
    return {row["id"]: {item["placeId"]: item["name"] for item in row["job"]["result"].get("items") or []} for row in rows}


def compare(before: dict[str, dict[int, str]], after: dict[str, dict[int, str]]) -> list[str]:
    if before.keys() != after.keys():
        raise ValueError(f"두 실행의 질문이 다릅니다: {sorted(before.keys() ^ after.keys())}")
    changed = [question for question in before if before[question].keys() != after[question].keys()]
    moved = [question for question in before if band(len(before[question])) != band(len(after[question]))]
    return [
        *(f"{label} " + ", ".join(f"{kind} {counts[kind]}" for kind in Band)
          for label, run in (("앞", before), ("뒤", after))
          for counts in [Counter(band(len(places)) for places in run.values())]),
        f"질문 {len(before)}개 중 추천이 달라진 질문 {len(changed)}개, 구간이 달라진 질문 {len(moved)}개",
        *(f"{question}: 빠짐 {[before[question][place] for place in before[question] if place not in after[question]]}, "
          f"들어옴 {[after[question][place] for place in after[question] if place not in before[question]]}"
          for question in changed),
    ]


if __name__ == "__main__":
    print("\n".join(compare(recommended(Path(sys.argv[1])), recommended(Path(sys.argv[2])))))
