"""기본 설명과 방문 후기를 함께 넣는 리랭커 입력을 모델 없이 검사한다."""
from __future__ import annotations

import os
from pathlib import Path
import re
import sys
from types import SimpleNamespace
from typing import Any
import unittest
from unittest.mock import AsyncMock, MagicMock, patch

sys.path[:0] = [str(Path(__file__).resolve().parents[1])]
from app.contextual.observation_search import ObservationFilter
from app.contextual.candidate_selection import CandidateMode
from app.contextual.contracts import ContentKind
from app.contextual.rerank_input import BaseAndReviewInput, NearestChunkInput, RerankInputMode, fit_sections, resolve_rerank_input

MAX_LENGTH = 60


def tokenizer(text: str, add_special_tokens: bool = True, return_offsets_mapping: bool = False) -> dict[str, Any]:
    """낱말 하나를 토큰 하나로 센다."""
    offsets = [match.span() for match in re.finditer(r"\S+", text)]
    return {"input_ids": [0] * (len(offsets) + 2 * add_special_tokens), "offset_mapping": offsets}


RERANKER = SimpleNamespace(model=SimpleNamespace(tokenizer=tokenizer, max_length=MAX_LENGTH))


def document(identifier: str, context: str, text: str) -> dict[str, Any]:
    return {"chunk_id": identifier, "context_version": "v1", "context_text": context, "chunk_text": text}


def row(place_id: int, *, base: dict | None = None, review: dict | None = None, description: str | None = None, others: tuple[dict, ...] = ()) -> dict[str, Any]:
    descriptions = [{**chunk, "semantic_score": .6} for chunk in (*others, base) if chunk] or None
    return {"place_id": place_id, "source_version": 1, "name": f"장소{place_id}", "description": description,
            "evidence": base, "semantic_score": .6, "review": review, "review_score": .8 if review else None, "descriptions": descriptions}


class RerankInputTests(unittest.IsolatedAsyncioTestCase):
    async def build(self, rows: list[dict[str, Any]], candidates: list[dict[str, Any]] | None = None, **settings: float) -> list[Any]:
        candidates = candidates or [{"place_id": entry["place_id"], "source_version": 1} for entry in rows]
        search = SimpleNamespace(_retrieve_base_and_review=AsyncMock(return_value=rows), **settings)
        return await BaseAndReviewInput().build(search, RERANKER, "질문", candidates, "[1]", None)

    async def test_sections_are_labelled_and_a_missing_review_is_not_filled(self) -> None:
        base, review = document("b", "공원.", "넓은 공원이다."), document("r", "[걷기·계단] 공원", "계단이 많다.")
        both, base_only, name_only = await self.build([row(1, base=base, review=review), row(2, base=base), row(3)])
        self.assertEqual(both.text, "[기본 설명]\n공원.\n\n넓은 공원이다.\n\n[방문 후기]\n[걷기·계단] 공원\n\n계단이 많다.")
        self.assertEqual(base_only.text, "[기본 설명]\n공원.\n\n넓은 공원이다.")
        self.assertEqual(name_only.text, "[기본 설명]\n장소3")

    async def test_review_below_the_minimum_similarity_is_left_out_of_text_and_evidence(self) -> None:
        base, review = document("b", "공원.", "넓은 공원이다."), document("r", "[경치] 공원", "예쁘다.")
        for minimum, attached in ((.8, True), (.81, False)):
            with self.subTest(minimum=minimum):
                place, = await self.build([row(1, base=base, review=review)], review_min_similarity=minimum)
                self.assertEqual("[방문 후기]" in place.text, attached)
                self.assertEqual([chunk["chunk_id"] for chunk in place.documents], ["b", "r"] if attached else ["b"])

    async def test_result_keeps_base_description_and_both_evidences(self) -> None:
        base, review = document("b", "공원.", "넓은 공원이다."), document("r", "[경치] 공원", "예쁘다.")
        candidates = [{"place_id": 2, "source_version": 1, "description": "예쁘다."}, {"place_id": 1, "source_version": 1}]
        inputs = await self.build([row(1, base=base), row(2, base=base, review=review)], candidates)
        ranked = BaseAndReviewInput().rank(None, candidates, inputs, [.2, .9])
        self.assertEqual([place["place_id"] for place, _ in ranked], [1, 2])
        winner = ranked[1][0]
        self.assertEqual(winner["description"], "공원.\n\n넓은 공원이다.")
        self.assertEqual([(chunk["chunk_id"], chunk["rerank_score"], chunk["semantic_score"]) for chunk in winner["reranked_evidence_chunks"]],
                         [("b", .2, .6), ("r", .2, .8)])
        for scores in ([.2], [.2, float("nan")]):
            with self.assertRaises(ValueError):
                BaseAndReviewInput().rank(None, candidates, inputs, scores)

    async def test_every_description_chunk_becomes_evidence_but_only_the_nearest_is_ranked(self) -> None:
        first, last = document("b1", "거리.", "골목이 얽혀 있다."), document("b2", "거리.", "외국인도 많다.")
        place, = await self.build([row(1, base=last, others=(first,), review=document("r", "[분위기] 거리", "활기차다."))])
        self.assertEqual([chunk["chunk_id"] for chunk in place.documents], ["b1", "b2", "r"])
        self.assertNotIn("골목이 얽혀 있다.", place.text)

    async def test_place_changed_during_the_search_is_rejected(self) -> None:
        for rows in ([], [{**row(1), "source_version": 2}]):
            with self.assertRaises(ValueError):
                await self.build(rows, [{"place_id": 1, "source_version": 1}])

    def test_neither_section_disappears_when_the_text_is_too_long(self) -> None:
        def words(prefix: str, count: int) -> str:
            return " ".join(f"{prefix}{index}" for index in range(count))
        for query_length, base_length, review_length in ((1, 500, 5), (1, 5, 500), (1, 500, 500), (500, 500, 500)):
            with self.subTest(query=query_length, base=base_length, review=review_length):
                query = words("q", query_length)
                base, review = fit_sections(query, words("b", base_length), words("r", review_length), tokenizer, MAX_LENGTH)
                self.assertTrue(base.startswith("b0 b1") and review.startswith("r0 r1"))
                kept = len(base.split()) + len(review.split())
                self.assertLessEqual(kept, MAX_LENGTH - 4 - min(query_length, MAX_LENGTH // 2))
                self.assertGreaterEqual(min(len(base.split()), len(review.split())), 5)
        self.assertEqual(fit_sections("q", "짧은 설명", "짧은 후기", tokenizer, MAX_LENGTH), ["짧은 설명", "짧은 후기"])

    def test_setting_selects_one_strategy_and_conditions_keep_their_evidence(self) -> None:
        observation = ObservationFilter(content_kinds=(ContentKind.MOVEMENT,))
        self.assertIsInstance(resolve_rerank_input(RerankInputMode.BASE_AND_REVIEW, None), BaseAndReviewInput)
        self.assertIsInstance(resolve_rerank_input(RerankInputMode.NEAREST_CHUNK, None), NearestChunkInput)
        for mode in RerankInputMode:
            self.assertIsInstance(resolve_rerank_input(mode, observation), NearestChunkInput)

    async def test_place_reviews_keep_similarity_order_without_repeats_up_to_the_limit(self) -> None:
        stubs = {f"app.{name}": SimpleNamespace(**{name: None}) for name in ("embedder", "reranker")}
        stubs["app.embedder"].embedder = SimpleNamespace(embed=lambda texts: [[1.0, 0.0]])
        with patch.dict(sys.modules, stubs):
            sys.modules.pop("app.recommendation_search", None)
            from app.recommendation_search import RecommendationSearch
        rows = [{"place_id": place_id, "document": document(identifier, "공원", text), "score": score} for place_id, identifier, text, score in (
            (1, "r1", "바람이 시원하다.", .9), (2, "r2", "사람이 많다.", .8), (1, "r3", "바람이 시원하다.", .7), (1, "r4", "벤치가 많다.", .6), (1, "r5", "넓다.", .5))]
        connection = SimpleNamespace(fetch=AsyncMock(return_value=rows))
        pool = MagicMock()
        pool.acquire.return_value.__aenter__ = AsyncMock(return_value=connection)
        found = await RecommendationSearch(pool).place_reviews("바람", [1, 2, 3], 2)
        self.assertEqual({place_id: [chunk["chunk_id"] for chunk in chunks] for place_id, chunks in found.items()}, {1: ["r1", "r4"], 2: ["r2"]})
        self.assertEqual(await RecommendationSearch(pool).place_reviews("바람", [], 2), {})

    def test_default_rollback_and_conflicting_settings(self) -> None:
        stubs = {f"app.{name}": SimpleNamespace(**{name: None}) for name in ("embedder", "reranker")}
        with patch.dict(sys.modules, stubs):
            sys.modules.pop("app.recommendation_search", None)
            from app.recommendation_search import RecommendationSearch
        def search(**environment: str) -> RecommendationSearch:
            with patch.dict(os.environ, environment):
                return RecommendationSearch(None)

        def mode(**environment: str) -> RerankInputMode:
            return search(**environment).rerank_input_mode
        adopted = {"CONTEXTUAL_CANDIDATES": "base-then-review", "CONTEXTUAL_REVIEW_MIN_SIMILARITY": "0.54"}
        rolled_back = {"CONTEXTUAL_CANDIDATES": "nearest-chunk", "CONTEXTUAL_REVIEW_MIN_SIMILARITY": "0"}
        for environment, expected in ((adopted, (CandidateMode.BASE_THEN_REVIEW, .54)), (rolled_back, (CandidateMode.NEAREST_CHUNK, 0))):
            configured = search(**environment)
            self.assertEqual((configured.candidate_mode, configured.review_min_similarity), expected)
        self.assertEqual(mode(), RerankInputMode.BASE_AND_REVIEW)
        self.assertEqual(mode(CONTEXTUAL_RERANK_INPUT="nearest-chunk", CONTEXTUAL_RERANK_EVIDENCE_PER_PLACE="2"), RerankInputMode.NEAREST_CHUNK)
        for environment in ({"CONTEXTUAL_RERANK_INPUT": "unknown"}, {"CONTEXTUAL_RERANK_EVIDENCE_PER_PLACE": "2"},
                            {"CONTEXTUAL_REVIEW_MIN_SIMILARITY": "1.1"}, {"CONTEXTUAL_REVIEW_MIN_SIMILARITY": "nan"},
                            {"CONTEXTUAL_CANDIDATES": "base-then-review", "CONTEXTUAL_RERANK_INPUT": "nearest-chunk"}):
            with self.assertRaises(ValueError):
                mode(**environment)


if __name__ == "__main__":
    unittest.main()
