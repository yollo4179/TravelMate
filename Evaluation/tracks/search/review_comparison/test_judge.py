"""채점 코드를 유료 호출 없이 검사한다. 사용법: python -m unittest test_judge (이 폴더에서)"""
from __future__ import annotations

import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest

import judge
from summarize_scores import DISAGREED, final_verdicts, summarize

QUESTION = {"id": "Q", "part": "experience", "query": "질문", "conditions": ["조용함", "앉을 곳"], "places": [1, 2],
            "tops": {"before": [1], "related": [2], "guaranteed": [1, 2]}}
MATERIAL = {1: {"place_id": 1, "name": "하나", "description": "조용한 공원이다. 벤치가 많다.", "reviews": []},
            2: {"place_id": 2, "name": "둘", "description": "넓은 광장이다.", "reviews": ["사람이 많고 시끄러웠다."]}}


def rows(*verdicts: tuple[int, int, str, str]) -> list[dict]:
    return [dict(zip(("place_id", "condition", "verdict", "quote"), verdict)) for verdict in verdicts]


GOOD = rows((1, 1, "충족", "조용한 공원이다."), (1, 2, "충족", "벤치가 많다."), (2, 1, "불충족", "사람이 많고 시끄러웠다."), (2, 2, "근거 없음", ""))


def completion(judgments: list[dict], finish: str = "stop") -> dict:
    return {"choices": [{"finish_reason": finish, "message": {"content": json.dumps({"judgments": judgments})}}],
            "usage": {"prompt_tokens": 1000, "completion_tokens": 100}}


class JudgeTests(unittest.IsolatedAsyncioTestCase):
    def test_every_place_and_condition_is_needed_and_invented_quotes_do_not_count(self) -> None:
        invented = [{**GOOD[0], "quote": "아주 고요한 숲이다."}, *GOOD[1:]]
        checked = judge.verdicts_from(completion(invented), QUESTION, MATERIAL)
        self.assertEqual([(row["verdict"], row["quote_missing"]) for row in checked],
                         [("근거 없음", True), ("충족", False), ("불충족", False), ("근거 없음", False)])
        for broken in (completion(GOOD[:3]), completion([*GOOD[:3], GOOD[0]]), completion(GOOD, "length")):
            with self.assertRaises(ValueError):
                judge.verdicts_from(broken, QUESTION, MATERIAL)

    def test_disagreement_is_not_correct_and_changes_are_counted_per_question(self) -> None:
        second = [{**GOOD[0], "verdict": "근거 없음"}, *GOOD[1:]]
        self.assertEqual(final_verdicts({**QUESTION, "passes": [GOOD, second]})[(1, 1)], DISAGREED)
        agreed = summarize([{**QUESTION, "passes": [GOOD, GOOD]}], {2})
        self.assertEqual(agreed["changes"]["before->related"], {"좋아짐": [], "나빠짐": ["Q(-1)"], "같음": []})
        self.assertEqual(agreed["methods"]["guaranteed"]["without_reviews"],
                         {"conditions": {"충족": 2, "불충족": 0, "근거 없음": 0, DISAGREED: 0}, "places": 1, "correct": 1})
        disputed = summarize([{**QUESTION, "passes": [GOOD, second]}], {2})
        self.assertEqual((disputed["methods"]["before"]["all"]["correct"], disputed["agreement"]), (0, .75))

    async def test_retries_once_and_stops_before_the_budget_is_exceeded(self) -> None:
        answers = [completion(GOOD[:1]), completion(GOOD)]

        async def create(**request: object) -> SimpleNamespace:
            answer = answers.pop(0)
            return SimpleNamespace(model_dump=lambda mode: answer, _request_id="test")
        client = SimpleNamespace(chat=SimpleNamespace(completions=SimpleNamespace(create=create)))
        with tempfile.TemporaryDirectory() as directory:
            settings = judge.ExecutionSettings(
                mode=judge.RunMode.LIVE, case_ids=("Q",), max_calls={judge.Operation.JUDGE: 5}, timeout_seconds=5, model=judge.MODEL,
                max_output_tokens=judge.MAX_OUTPUT_TOKENS, parameters={}, configuration_sha256="test")
            runner = judge.Judge(judge.RunControl(settings, Path(directory) / "attempts.jsonl"), client, MATERIAL, 0)
            self.assertEqual(len(await runner.ask(QUESTION, [2, 1])), 4)
            self.assertEqual((runner.retries, round(runner.spent_usd, 4)), (1, .008))
            runner.spent_usd = judge.BUDGET_USD - .01
            with self.assertRaises(judge.ExecutionBlocked):
                await runner.ask(QUESTION, [1, 2])


if __name__ == "__main__":
    unittest.main()
