"""새 문제를 모을 때 앱과 같은 규칙으로 충족 조건만 고르는지 본다."""
from __future__ import annotations

from pathlib import Path
import sys
from typing import Any
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))

from Evaluation.tracks.search.support_check.collect import items_of, spoken_condition

QUESTION = {"id": "F1", "query": "조용한 곳 알려줘."}


def judgment(conditions: list[str], given: list[dict[str, Any]], answers_per_place: int = 1) -> dict[str, Any]:
    return {
        "input": {"places": [{"placeId": 7, "name": "공원", "sentences": [{"id": 1, "from": "후기", "text": "한적하다"}]}]},
        "answer": {"conditions": conditions, "places": [{"placeId": 7, "judgments": given}] * answers_per_place},
    }


def verdict(condition: int, supports: list[int], opposes: list[int] | None = None, answered: str = "MET") -> dict[str, Any]:
    return {"condition": condition, "supports": supports, "opposes": opposes or [], "verdict": answered}


class CollectTest(unittest.TestCase):
    def test_region_and_empty_wishes_are_not_conditions(self) -> None:
        self.assertEqual(
            [spoken_condition(text) for text in ("서울 안", "서울에서 조용한 곳", "볼 만한 곳", "서울숲 산책")],
            [None, "조용한 곳", None, "서울숲 산책"],
        )

    def test_keeps_a_met_condition_with_its_sentences(self) -> None:
        items = items_of(QUESTION, judgment(["서울 안", "조용한 곳"], [verdict(1, [1]), verdict(2, [1])]))
        self.assertEqual([(item["id"], item["condition"], item["sentences"]) for item in items],
                         [("F1-7-2", "조용한 곳", [{"source": "후기", "text": "한적하다"}])])

    def test_drops_answers_the_app_does_not_accept_as_met(self) -> None:
        rejected = ([verdict(1, [1], [1])], [verdict(1, [9])], [verdict(1, [])], [verdict(1, [1], answered="NO_EVIDENCE")], [verdict(1, [1])] * 2)
        self.assertEqual([items_of(QUESTION, judgment(["조용한 곳"], given)) for given in rejected], [[]] * len(rejected))
        self.assertEqual(items_of(QUESTION, judgment(["조용한 곳"], [verdict(1, [1])], answers_per_place=2)), [])


if __name__ == "__main__":
    unittest.main()
