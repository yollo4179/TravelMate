"""가린 채점(grades.txt), 원문 확인(check4.txt), 가린 뒤 고친 것(corrections.txt)으로 가)와 나) 표를 만든다.

사용법: python -m Evaluation.tracks.plain_llm.score <결과 폴더>
"""
import json
import statistics
import sys
from collections import Counter
from pathlib import Path
from typing import Any

SIDES = ("APP", "PLAIN", "WEB")
CRITERIA = ("1 있고 갈 수 있음", "2 질문에 맞음", "3 틀린 사실 없음", "4 원문에서 확인")


def rows(path: Path) -> list[dict[str, Any]]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]


def pairs(path: Path) -> dict[str, str]:
    words = path.read_text(encoding="utf-8").split()
    return dict(zip(words[::2], words[1::2], strict=True))


def blind_grades(path: Path) -> dict[str, str]:
    table = [line.split() for line in path.read_text(encoding="utf-8").splitlines()]
    return {f"{question}-{number}": grade for question, *grades in table for number, grade in enumerate(grades, 1)}


def app_costs(root: Path) -> dict[str, float]:
    """앱은 한 질문씩 차례로 물었으므로, 라우터 호출이 나올 때마다 다음 질문이 시작된 것이다."""
    calls = rows(root / "app-proxy/llm-cost.jsonl")
    starts = [index for index, call in enumerate(calls) if call["output"].startswith("lili_router")]
    questions = [row["id"] for row in rows(root / "app/answers.jsonl")]
    if len(starts) != len(questions):
        raise ValueError(f"라우터 호출 {len(starts)}번과 질문 {len(questions)}개가 다르다")
    totals = [0.0] + [calls[end - 1]["total"] for end in [*starts[1:], len(calls)]]
    return {question: after - before for question, before, after in zip(questions, totals, totals[1:], strict=False)}


def usable(grade: str) -> bool:
    return grade[:2] == "OO" and grade[2] != "X"


def main(root: Path) -> None:
    key = json.loads((root / "blind/key.json").read_text(encoding="utf-8"))
    blind = blind_grades(root / "blind/grades.txt")
    if blind.keys() != key.keys():
        raise ValueError("채점한 줄과 답한 줄이 다르다")
    sources = {item: "O" if place["side"] == "APP" else "X" for item, place in key.items()} | pairs(root / "blind/check4.txt")
    corrected = blind | pairs(root / "blind/corrections.txt")
    app = rows(root / "app/answers.jsonl")
    llm = {side: rows(root / f"{side.lower()}.jsonl") for side in SIDES[1:]}
    cost = {"APP": app_costs(root)} | {side: {row["id"]: row["cost"] for row in llm[side]} for side in llm}
    seconds = {"APP": {row["id"]: row["seconds"] for row in app}} | {side: {row["id"]: row["seconds"] for row in llm[side]} for side in llm}
    for group in "AB":
        questions = [row["id"] for row in app if row["id"][0] == group]
        for side in SIDES:
            placed = [item for item in key if key[item]["side"] == side and item[0] == group]
            print(f"\n[{group} {side}] 답한 곳 {len(placed)}, 빈손 {sum(not any(i.startswith(q) for i in placed) for q in questions)}/{len(questions)}")
            for name, grades in (("가린 채점", blind), ("고친 뒤", corrected)):
                counts = [Counter(grades[item][index] for item in placed) for index in range(3)] + [Counter(sources[item] for item in placed)]
                good = sum(any(usable(grades[item]) for item in placed if item.startswith(question)) for question in questions)
                print(f"  {name}: 쓸 만한 곳 있음 {good}/{len(questions)};", "; ".join(f"{label} {c['O']}/{c['X']}/{c['U']}" for label, c in zip(CRITERIA, counts, strict=True)))
            times = [seconds[side][question] for question in questions]
            print(f"  시간 중앙값 {statistics.median(times):.1f}초, 최대 {max(times):.1f}초; 질문당 ${statistics.mean(cost[side][q] for q in questions):.4f}")
        shown = [min(row["shownSeconds"].values()) for row in app if row["id"] in questions and row["shownSeconds"]]
        print(f"  앱 첫 화면 중앙값 {statistics.median(shown):.1f}초 ({len(shown)}개 질문)")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
