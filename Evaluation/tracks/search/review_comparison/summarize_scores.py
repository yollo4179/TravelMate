"""채점 결과를 방식별로 센다. 규칙은 SCORING.md에 있다. 사용법: python summarize_scores.py <scored.json> <요약 json>"""
from __future__ import annotations

import asyncio
from collections import Counter
from enum import StrEnum
import json
from pathlib import Path
import sys
from typing import Any

from judge import METHODS, Verdict

DISAGREED = "두 채점 다름"


class Change(StrEnum):
    BETTER = "좋아짐"
    WORSE = "나빠짐"
    SAME = "같음"


def final_verdicts(question: dict[str, Any]) -> dict[tuple[int, int], str]:
    first, second = ({(row["place_id"], row["condition"]): row["verdict"] for row in judgments} for judgments in question["passes"])
    return {key: verdict if second[key] == verdict else DISAGREED for key, verdict in first.items()}


def correct_places(question: dict[str, Any]) -> set[int]:
    """모든 조건이 두 번 모두 충족인 장소."""
    failed = {place_id for (place_id, _), verdict in final_verdicts(question).items() if verdict != Verdict.MET}
    return set(question["places"]) - failed


def count_verdicts(questions: list[dict[str, Any]], method: str, places_kept: Any) -> dict[str, int]:
    counts = Counter(
        verdict for question in questions for (place_id, _), verdict in final_verdicts(question).items()
        if place_id in question["tops"][method] and places_kept(place_id))
    return {name: counts[name] for name in (*[verdict.value for verdict in Verdict], DISAGREED)}


def count_places(questions: list[dict[str, Any]], method: str, places_kept: Any) -> dict[str, int]:
    shown = [(question, place_id) for question in questions for place_id in question["tops"][method] if places_kept(place_id)]
    return {"places": len(shown), "correct": sum(place_id in correct_places(question) for question, place_id in shown)}


def changes(questions: list[dict[str, Any]], old: str, new: str) -> dict[str, list[str]]:
    result: dict[str, list[str]] = {change.value: [] for change in Change}
    for question in questions:
        correct = correct_places(question)
        difference = len(correct & set(question["tops"][new])) - len(correct & set(question["tops"][old]))
        change = Change.BETTER if difference > 0 else Change.WORSE if difference < 0 else Change.SAME
        result[change.value].append(f"{question['id']}({difference:+d})" if difference else question["id"])
    return result


def summarize(questions: list[dict[str, Any]], reviewed: set[int]) -> dict[str, Any]:
    groups = {"all": lambda place_id: True, "with_reviews": reviewed.__contains__, "without_reviews": lambda place_id: place_id not in reviewed}
    verdicts = [verdict for question in questions for verdict in final_verdicts(question).values()]
    return {
        "questions": len(questions),
        "condition_judgments": len(verdicts),
        "agreement": round(1 - verdicts.count(DISAGREED) / len(verdicts), 4),
        "methods": {method: {name: {"conditions": count_verdicts(questions, method, kept), **count_places(questions, method, kept)}
                             for name, kept in groups.items()} for method in METHODS},
        "changes": {f"{old}->{new}": changes(questions, old, new)
                    for old, new in (("before", "related"), ("before", "guaranteed"), ("related", "guaranteed"))},
    }


async def main(source: Path, target: Path) -> None:
    from common_reader import reviewed_chunks
    document = json.loads(source.read_text(encoding="utf-8"))
    reviewed = set((await reviewed_chunks()).values())
    parts = {part: [question for question in document["questions"] if question["part"] == part] for part in ("experience", "location")}
    summary = {
        "calls": document["calls"], "retries": document["retries"], "spent_usd": round(document["spent_usd"], 4),
        "quotes_not_in_material": sum(row["quote_missing"] for question in document["questions"] for judgments in question["passes"] for row in judgments),
        **{part: summarize(questions, reviewed) for part, questions in parts.items()},
        # 후기 인용은 넣지 않는다.
        "disagreements": [
            {"id": question["id"], "place_id": place_id, "condition": question["conditions"][condition - 1],
             "verdicts": [next(row["verdict"] for row in judgments if (row["place_id"], row["condition"]) == (place_id, condition)) for judgments in question["passes"]],
             "methods": [method for method in METHODS if place_id in question["tops"][method]]}
            for question in document["questions"] for (place_id, condition), verdict in final_verdicts(question).items() if verdict == DISAGREED],
    }
    target.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    asyncio.run(main(Path(sys.argv[1]), Path(sys.argv[2])))
