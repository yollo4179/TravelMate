"""Faithfulness 코드를 유료 호출 없이 검사한다. 사용법: python -m unittest test_faithfulness (이 폴더에서, ragas 필요)"""
from __future__ import annotations

import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest

import faithfulness as target


def place(name: str, **distance: int) -> dict:
    evidence = [{"original": {"source_type": kind, "title": "제목", "chunk_text": text}, "generatedSupplement": {"context_text": "분류"}}
                for kind, text in (("tourapi", "조용한 공원이다."), ("web_excerpt", "한적했다."))]
    return {"name": name, "selectedEvidence": evidence, **distance}


ENTRY = {
    "id": "Q", "rejected_by_app": None, "answer": {"dialogue": [{"text": "조용한 공원이야."}, {"text": "주차도 편해."}]},
    "input": {"message": "조용한 곳", "executionFacts": {"returnedLocations": [{"region": "서울", "city": "종로"}]},
              "serverEvidence": {"data": {"candidates": [place("하나", distanceMeters=300, estimatedWalkMinutes=6)],
                                          "appliedLocation": {"type": "CURRENT_LOCATION", "label": "현재 위치", "radiusMeters": 1000}}}},
}


class FaithfulnessTests(unittest.IsolatedAsyncioTestCase):
    def test_contexts_hold_everything_given_to_the_writer(self) -> None:
        text = "\n".join(target.contexts(ENTRY))
        for expected in ("장소: 하나", "[TourAPI 설명]", "한적했다.", "거리 300m, 추정 도보 6분", "서울 종로", '"radiusMeters": 1000'):
            self.assertIn(expected, text)

    async def test_score_is_the_supported_share_and_the_budget_stops_the_run(self) -> None:
        verdicts = [{"statement": "a", "reason": "r", "verdict": 1}, {"statement": "b", "reason": "r", "verdict": 0}]
        answers = [{"statements": ["a", "b"]}, {"statements": verdicts[:1]}, {"statements": verdicts}]

        async def create(**request: object) -> SimpleNamespace:
            document = {"choices": [{"finish_reason": "stop", "message": {"content": json.dumps(answers.pop(0))}}],
                        "usage": {"prompt_tokens": 1000, "completion_tokens": 100}}
            return SimpleNamespace(model_dump=lambda mode: document, _request_id="test")
        client = SimpleNamespace(chat=SimpleNamespace(completions=SimpleNamespace(create=create)))
        with tempfile.TemporaryDirectory() as directory:
            settings = target.ExecutionSettings(
                mode=target.RunMode.LIVE, case_ids=("Q",), max_calls={target.Operation.JUDGE: 5}, timeout_seconds=5, model=target.MODEL,
                max_output_tokens=target.MAX_OUTPUT_TOKENS, parameters={}, configuration_sha256="test")
            llm = target.BudgetedRagasLlm(target.RunControl(settings, Path(directory) / "attempts.jsonl"), client, 0)
            result = await target.score(llm, ENTRY)
            # 판정 수가 모자란 첫 답은 한 번만 다시 부른다.
            self.assertEqual((result["score"], llm.retries, round(llm.spent_usd, 4)), (.5, 1, .012))
            self.assertEqual([row["statement"] for row in result["statements"] if not row["verdict"]], ["b"])
            llm.spent_usd = target.BUDGET_USD - .01
            with self.assertRaises(target.ExecutionBlocked):
                await target.score(llm, ENTRY)


if __name__ == "__main__":
    unittest.main()
