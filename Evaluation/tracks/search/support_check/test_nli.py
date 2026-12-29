import unittest

from .checks import Evidence
from .hypothesis import hypothesis
from .nli import choose_threshold, evidence_scores


class HypothesisTest(unittest.TestCase):
    def test_makes_a_sentence_from_the_ending(self) -> None:
        cases = {
            "볼거리가 알참": "이곳은 볼거리가 알차다.",
            "멋스러움": "이곳은 멋스럽다.",
            "평일 낮에 한산함": "이곳은 평일 낮에 한산하다.",
            "계단이 거의 없는": "이곳은 계단이 거의 없는 곳이다.",
            "조용한 공원": "이곳은 조용한 공원이다.",
            "앉아 있고 싶어": "이곳은 앉아 있기에 좋은 곳이다.",
            "특이한 기념품": "이곳에서는 특이한 기념품을 즐길 수 있다.",
        }
        self.assertEqual(cases, {condition: hypothesis(condition) for condition in cases})


class NliTest(unittest.TestCase):
    def test_uses_the_best_sentence_and_asks_each_pair_once(self) -> None:
        asked: list[tuple[str, str]] = []

        def entails(pairs: list[tuple[str, str]]) -> list[float]:
            asked.extend(pairs)
            return [0.9 if premise == "조용하다" else 0.1 for premise, _ in pairs]

        evidences = [Evidence("1", "조용함", ("넓다", "조용하다")), Evidence("2", "조용함", ("넓다",))]
        self.assertEqual({"1": 0.9, "2": 0.1}, evidence_scores(evidences, entails))
        self.assertEqual(2, len(asked))

    def test_keeps_the_most_right_evidence_among_qualified_thresholds(self) -> None:
        scores = {"a": 0.9, "b": 0.8, "c": 0.7, "d": 0.6, "e": 0.5}
        labels = {"a": "맞음", "b": "맞음", "c": "맞음", "d": "맞음", "e": "틀림"}
        self.assertEqual((0.6, True), choose_threshold(scores, labels))

    def test_reports_when_no_threshold_qualifies(self) -> None:
        self.assertEqual((0.9, False), choose_threshold({"a": 0.9, "b": 0.8}, {"a": "약함", "b": "틀림"}))


if __name__ == "__main__":
    unittest.main()
