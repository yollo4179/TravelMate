"""후보 장소마다 리랭커에 넣을 글을 만들고, 점수를 다시 장소에 붙인다."""
from __future__ import annotations

import math
from dataclasses import dataclass
from enum import StrEnum
from typing import Any, Protocol

from anyio import to_thread
from opentelemetry.trace import get_current_span

from .observation_search import ObservationFilter
from .ranking import EvidenceCount, EvidencePair, build_pairs, evidence_document, rank_places, validate_token_budget

# 질문과 글을 이어 붙일 때 모델이 더하는 구분 토큰과, 두 부분을 이으며 달라질 수 있는 토큰의 여유분.
RESERVED_TOKENS = 8


class RerankInputMode(StrEnum):
    # 이전 방식: 질문과 가장 가까운 청크만 넣는다. 후기가 가장 가까우면 기본 설명이 빠진다.
    NEAREST_CHUNK = "nearest-chunk"
    BASE_AND_REVIEW = "base-and-review"


class InputSection(StrEnum):
    BASE = "[기본 설명]"
    REVIEW = "[방문 후기]"


@dataclass(frozen=True)
class PlaceInput:
    text: str
    description: str
    documents: tuple[dict[str, Any], ...]


class RerankInputStrategy(Protocol):
    def supports(self, mode: RerankInputMode, observation: ObservationFilter | None) -> bool: ...

    async def build(
        self,
        search: Any,
        reranker: Any,
        query: str,
        candidates: list[dict[str, Any]],
        vector: str,
        observation: ObservationFilter | None,
    ) -> list[EvidencePair] | list[PlaceInput]: ...

    def rank(
        self,
        search: Any,
        candidates: list[dict[str, Any]],
        inputs: list[Any],
        scores: list[float],
    ) -> list[tuple[dict[str, Any], float]]: ...


class NearestChunkInput:
    def supports(self, mode: RerankInputMode, observation: ObservationFilter | None) -> bool:
        # 관찰 조건이 있는 검색은 조건에 맞는 근거 자체를 평가해야 하므로 기본 설명으로 바꾸지 않는다.
        return mode == RerankInputMode.NEAREST_CHUNK or observation is not None

    async def build(
        self,
        search: Any,
        reranker: Any,
        query: str,
        candidates: list[dict[str, Any]],
        vector: str,
        observation: ObservationFilter | None,
    ) -> list[EvidencePair]:
        count = getattr(search, "evidence_count", EvidenceCount.ONE)
        if count == EvidenceCount.ONE:
            return build_pairs(candidates, [], count)
        conditions = {"observation": observation} if observation is not None else {}
        pairs = build_pairs(candidates, await search._retrieve_evidence(candidates, vector, count, **conditions), count)
        texts = [pair.text for pair in pairs]
        lengths = await to_thread.run_sync(lambda: reranker.input_token_lengths(query, texts))
        validate_token_budget(pairs, lengths)
        get_current_span().set_attribute("reranking.input_tokens", sum(lengths))
        return pairs

    def rank(
        self,
        search: Any,
        candidates: list[dict[str, Any]],
        inputs: list[EvidencePair],
        scores: list[float],
    ) -> list[tuple[dict[str, Any], float]]:
        if getattr(search, "evidence_count", EvidenceCount.ONE) != EvidenceCount.ONE:
            return rank_places(candidates, inputs, scores)
        return sorted(zip(candidates, scores, strict=True), key=lambda item: item[1], reverse=True)


class BaseAndReviewInput:
    """기본 설명 1개와 가장 가까운 방문 후기 최대 1개를 한 글로 이어 장소마다 한 번만 평가한다.

    질문과의 유사도가 search.review_min_similarity보다 낮은 후기는 붙이지 않는다.
    상관없는 후기를 붙이면 설명만으로 맞던 장소의 점수가 내려간다.
    """

    def supports(self, mode: RerankInputMode, observation: ObservationFilter | None) -> bool:
        return mode == RerankInputMode.BASE_AND_REVIEW and observation is None

    async def build(
        self,
        search: Any,
        reranker: Any,
        query: str,
        candidates: list[dict[str, Any]],
        vector: str,
        observation: ObservationFilter | None,
    ) -> list[PlaceInput]:
        rows = {row["place_id"]: row for row in await search._retrieve_base_and_review(candidates, vector)}
        if any(candidate["place_id"] not in rows or rows[candidate["place_id"]]["source_version"] != candidate["source_version"]
               for candidate in candidates):
            raise ValueError("후보 검색 이후 장소 버전이나 활성 상태가 변경되었습니다")
        min_similarity = getattr(search, "review_min_similarity", 0.0)
        ordered = [_without_unrelated_review(rows[candidate["place_id"]], min_similarity) for candidate in candidates]
        return await to_thread.run_sync(lambda: [
            self._place_input(row, query, reranker.model.tokenizer, reranker.model.max_length)
            for row in ordered
        ])

    @staticmethod
    def _place_input(row: dict[str, Any], query: str, tokenizer: Any, max_length: int) -> PlaceInput:
        base = evidence_document(row["evidence"])
        review = evidence_document(row["review"])
        description = _document_text(base) if base else row["description"] or row["name"]
        base_section = f"{InputSection.BASE}\n{description}"
        text = base_section if review is None else "\n\n".join(fit_sections(
            query,
            base_section,
            f"{InputSection.REVIEW}\n{_document_text(review)}",
            tokenizer,
            max_length,
        ))
        documents = tuple(
            {**document, "semantic_score": float(score)}
            for document, score in ((base, row["semantic_score"]), (review, row["review_score"]))
            if document
        )
        return PlaceInput(text, description, documents)

    def rank(
        self,
        search: Any,
        candidates: list[dict[str, Any]],
        inputs: list[PlaceInput],
        scores: list[float],
    ) -> list[tuple[dict[str, Any], float]]:
        if len(inputs) != len(scores) or not all(math.isfinite(score) for score in scores):
            raise ValueError("리랭킹 점수 개수 또는 값이 유효하지 않습니다")
        ranked = [
            ({
                **candidate,
                # 후기가 장소 설명 자리에 나가지 않게 한다. 후기는 근거 목록에 담긴다.
                "description": place_input.description,
                "reranked_evidence_chunks": [{**document, "rerank_score": score} for document in place_input.documents],
            }, score)
            for candidate, place_input, score in zip(candidates, inputs, scores, strict=True)
        ]
        return sorted(ranked, key=lambda item: item[1], reverse=True)


def _without_unrelated_review(row: dict[str, Any], min_similarity: float) -> dict[str, Any]:
    related = row["review"] is not None and row["review_score"] >= min_similarity
    return row if related else {**row, "review": None, "review_score": None}


def _document_text(document: dict[str, Any]) -> str:
    return document.get("search_text") or f"{document['context_text']}\n\n{document['chunk_text']}"


def fit_sections(query: str, base: str, review: str, tokenizer: Any, max_length: int) -> list[str]:
    """길이를 넘으면 각자 뒤를 잘라 둘 다 남긴다. 모델에 맡기면 뒤에 놓인 후기가 통째로 사라진다."""
    # 질문이 아주 길어도 글에 절반은 남긴다. 그때 넘치는 질문은 모델이 자른다.
    budget = max(max_length // 2, max_length - len(tokenizer(query)["input_ids"])) - RESERVED_TOKENS
    sections = [
        (text, tokenizer(text, add_special_tokens=False, return_offsets_mapping=True)["offset_mapping"])
        for text in (base, review)
    ]
    base_length, review_length = (len(offsets) for _, offsets in sections)
    review_limit = min(review_length, max(budget // 2, budget - base_length))
    return [
        text if len(offsets) <= limit else text[:offsets[limit - 1][1]]
        for (text, offsets), limit in zip(sections, (budget - review_limit, review_limit), strict=True)
    ]


RERANK_INPUTS: tuple[RerankInputStrategy, ...] = (NearestChunkInput(), BaseAndReviewInput())


def resolve_rerank_input(mode: RerankInputMode, observation: ObservationFilter | None) -> RerankInputStrategy:
    matches = [strategy for strategy in RERANK_INPUTS if strategy.supports(mode, observation)]
    if len(matches) != 1:
        raise ValueError("리랭커 입력 방식은 정확히 하나여야 합니다")
    return matches[0]
