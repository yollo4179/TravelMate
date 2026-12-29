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

    def test_only_the_models_fact_sentences_and_what_it_was_given_are_scored(self) -> None:
        lines = [("REASON", "조용해요."), ("REASON", "후기에 이렇게 나와 있어요: “한적했다.”"), ("CAUTION", "이 조건은 이야기가 엇갈려요: 조용함. 반대되는 말은 “붐빈다.”"),
                 ("CAUTION", "주말엔 붐빈다고 해요."), ("UNVERIFIED", "확인하지 못했어요: 주차")]
        entry = {"id": "Q", "message": "조용한 곳", "talk": "같이 볼까?", "evidence": [{"placeId": 1, "name": "하나"}],
                 "placeNotes": [{"placeId": 1, "lines": [{"kind": kind, "text": text} for kind, text in lines]}],
                 "explanationInput": {"places": [{"name": "하나", "reasons": [{"id": 1, "from": "장소 설명", "text": "조용하다."}],
                                                  "cautions": [{"supports": [], "opposes": [{"id": 2, "from": "후기", "text": "주말엔 붐빈다."}]}]}]}}
        facts = target.format_of([entry])
        self.assertIs(facts, target.FactSentences)
        self.assertEqual(facts.text(entry), "하나: 조용해요.\n하나: 주말엔 붐빈다고 해요.")
        self.assertEqual(facts.contexts(entry), ["장소: 하나\n[장소 설명] 조용하다.\n[후기] 주말엔 붐빈다."])
        self.assertIs(target.format_of([ENTRY]), target.WholeDialogue)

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
            llm = target.BudgetedRagasLlm(target.RunControl(settings, Path(directory) / "attempts.jsonl"), client, 0, 2.00)
            result = await target.score(llm, ENTRY)
            # 판정 수가 모자란 첫 답은 한 번만 다시 부른다.
            self.assertEqual((result["score"], llm.retries, round(llm.spent_usd, 4)), (.5, 1, .012))
            self.assertEqual([row["statement"] for row in result["statements"] if not row["verdict"]], ["b"])
            llm.spent_usd = llm.budget_usd - .01
            with self.assertRaises(target.ExecutionBlocked):
                await target.score(llm, ENTRY)


if __name__ == "__main__":
    unittest.main()
