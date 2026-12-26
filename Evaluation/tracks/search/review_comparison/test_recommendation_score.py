"""채점 코드를 유료 호출 없이 검사한다. 사용법: python -m unittest test_recommendation_score (이 폴더에서)"""
from __future__ import annotations

import json
import unittest

import recommendation_score as target

QUESTION = {"id": "Q", "group": "g", "query": "질문", "conditions": ["조용함"], "places": [1, 2, 3, 4], "before": [1, 2, 3], "after": [1, 3, 4]}
MATERIAL = {number: {"name": f"곳{number}", "description": "조용한 공원이다.", "reviews": ["사람이 많고 시끄러웠다."]} for number in QUESTION["places"]}
QUIET, NOISY = "조용한 공원이다.", "사람이 많고 시끄러웠다."


def judged(*quotes: tuple[str, str]) -> list[dict]:
    rows = [{"place_id": place_id, "condition": 1, "met_quote": met, "not_met_quote": against}
            for place_id, (met, against) in zip(QUESTION["places"], quotes)]
    completion = {"choices": [{"finish_reason": "stop", "message": {"content": json.dumps({"judgments": rows})}}]}
    return target.verdicts_from(completion, QUESTION, MATERIAL)


class RecommendationScoreTests(unittest.TestCase):
    def test_the_quotes_decide_the_verdict(self) -> None:
        rows = judged((QUIET, ""), ("", NOISY), (QUIET, NOISY), ("아주 고요한 숲이다.", ""))
        self.assertEqual([row["verdict"] for row in rows], ["충족", "불충족", "엇갈림", "근거 없음"])
        self.assertEqual([row["dropped_quotes"] for row in rows], [0, 0, 0, 1])

    def test_precision_counts_places_met_in_both_passes_and_empty_slots_as_wrong(self) -> None:
        first = judged((QUIET, ""), ("", NOISY), (QUIET, ""), (QUIET, ""))
        second = judged((QUIET, ""), ("", NOISY), (QUIET, NOISY), (QUIET, ""))
        summary = target.summarize([{**QUESTION, "passes": [first, second]}, {**QUESTION, "id": "R", "after": [1], "passes": [first, first]}], [])
        self.assertEqual((summary["before"]["correct"], summary["after"]["correct"]), (3, 3))
        self.assertAlmostEqual(summary["after"]["at_3"], (2 / 3 + 1 / 3) / 2)
        self.assertEqual(summary["fewer_than_3"], ["R"])
        self.assertEqual((summary["better"], summary["worse"]), (1, 1))
        self.assertEqual([entry["place_id"] for entry in summary["opposed_once"]], [3])

    def test_a_silent_or_claimed_opposition_is_a_violation_but_an_unverified_one_is_counted_apart(self) -> None:
        treatments = [{"id": name, "passes": passes} for name, passes in (
            ("claimed", ["맞다고 함", "반대되는 내용을 알림"]), ("silent", ["말하지 않음"] * 2),
            ("unverified", ["확인하지 못했다고 함"] * 2), ("told", ["반대되는 내용을 알림"] * 2))]
        summary = target.summarize([{**QUESTION, "passes": [judged(*[(QUIET, "")] * 4)] * 2}], treatments)
        self.assertEqual(summary["violating_questions"], ["claimed", "silent"])
        self.assertEqual(summary["missed_but_unverified"], ["unverified"])

    def test_opposition_is_looked_for_only_in_recommended_places(self) -> None:
        passes = [judged(*[("", NOISY)] * 4)] * 2
        self.assertEqual([entry["place_id"] for entry in target.opposed_conditions({**QUESTION, "passes": passes}, 2)], [1, 3, 4])


if __name__ == "__main__":
    unittest.main()
