"""근거 확인 방법들이 앱과 같은 규칙으로 통과를 정하고, 모르는 답을 통과로 세지 않는지 본다."""
from __future__ import annotations

from pathlib import Path
import sys
import tempfile
from typing import Any
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from tracks.search.support_check.checks import Evidence, Ledger, Method, Rating, registry, select

QUIET = Evidence("quiet", "조용한 곳", ("한적하다", "쉼터가 있다"))
CROWDED = Evidence("crowded", "조용한 곳", ("쉼터가 있다",))
EVIDENCES = (QUIET, CROWDED)


class FakeScores:
    def __init__(self) -> None:
        self.calls: list[tuple[str, list[str]]] = []

    def execute(self, query: str, texts: list[str]) -> list[float]:
        self.calls.append((query, texts))
        return [0.01 if text == "한적하다" else 0.0099 for text in texts]


class FakeAnswers:
    cost = 0.0

    def __init__(self, answer: dict[str, Any]) -> None:
        self.answer = answer
        self.users: list[dict[str, Any]] = []

    def execute(self, name: str, user: dict[str, Any], schema: dict[str, Any]) -> dict[str, Any]:
        self.users.append(user)
        return self.answer


def rated(number: int, rating: Rating) -> dict[str, Any]:
    return {"number": number, "missing": "", "rating": rating.value}


class SupportCheckTest(unittest.TestCase):
    def passed(self, method: Method, answers: FakeAnswers, scores: FakeScores) -> dict[str, bool]:
        return select(registry(answers, scores), method).execute(EVIDENCES)

    def test_reranker_asks_once_per_condition_and_keeps_scores_at_the_limit(self) -> None:
        scores = FakeScores()
        self.assertEqual(self.passed(Method.RERANKER, FakeAnswers({}), scores), {"quiet": True, "crowded": False})
        self.assertEqual(scores.calls, [("조용한 곳", ["한적하다", "쉼터가 있다"])])

    def test_no_check_keeps_everything(self) -> None:
        self.assertEqual(self.passed(Method.NO_CHECK, FakeAnswers({}), FakeScores()), {"quiet": True, "crowded": True})

    def test_short_condition_replaces_only_the_reranker_query(self) -> None:
        scores = FakeScores()
        self.passed(Method.SHORT_CONDITION, FakeAnswers({"cores": ["조용함"]}), scores)
        self.assertEqual([query for query, _ in scores.calls], ["조용함"])

    def test_second_judgment_passes_only_a_single_correct_answer(self) -> None:
        answers = FakeAnswers({"items": [rated(1, Rating.CORRECT), rated(2, Rating.CORRECT), rated(2, Rating.WEAK)]})
        self.assertEqual(self.passed(Method.SECOND_JUDGMENT, answers, FakeScores()), {"quiet": True, "crowded": False})

    def test_second_judgment_does_not_pass_a_missing_answer(self) -> None:
        answers = FakeAnswers({"items": [rated(1, Rating.WEAK)]})
        self.assertEqual(self.passed(Method.SECOND_JUDGMENT, answers, FakeScores()), {"quiet": False, "crowded": False})

    def test_second_judgment_sees_only_conditions_and_sentences(self) -> None:
        answers = FakeAnswers({"items": []})
        self.passed(Method.SECOND_JUDGMENT, answers, FakeScores())
        self.assertEqual(answers.users, [{"conditions": [{"condition": "조용한 곳", "items": [
            {"number": 1, "sentences": QUIET.sentences}, {"number": 2, "sentences": CROWDED.sentences}]}]}])

    def test_ledger_keeps_counting_after_a_restart_and_stops_at_the_limit(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "cost.jsonl"
            Ledger(path, 1.0).record("second_judgment", {"input_tokens": 1_000_000, "output_tokens": 100_000})
            with self.assertRaises(RuntimeError):
                Ledger(path, 1.0).require_budget()


if __name__ == "__main__":
    unittest.main()
