"""리랭킹할 후보 장소를 뽑는 방법. 후보 SQL은 하나를 함께 쓰고, 볼 청크의 종류만 바꾼다."""
from __future__ import annotations

from dataclasses import dataclass
from enum import StrEnum
from typing import Any, Protocol

from .excerpts import VISIT_TOPICS, ReviewedExcerptModule
from .observation_search import ObservationFilter

# 잠정값(2026-12-26). 평가 질문 30개를 보고 다시 고르지 않는다.
MAX_REVIEW_CANDIDATES = 15


class CandidateMode(StrEnum):
    # 기본 설명과 후기를 가리지 않고 가장 가까운 청크로 장소 순위를 정한다.
    NEAREST_CHUNK = "nearest-chunk"
    # 기본 설명으로 뽑은 후보를 모두 지키고, 관련 있는 후기로 찾은 장소를 더한다.
    BASE_THEN_REVIEW = "base-then-review"


class CandidateScope(Protocol):
    def chunk_sql(self, parameters: list[Any]) -> str: ...

    def place_conditions(self, parameters: list[Any]) -> list[str]: ...


def _bind(parameters: list[Any], value: Any) -> str:
    parameters.append(value)
    return f"${len(parameters)}"


@dataclass(frozen=True)
class BaseChunks:
    def chunk_sql(self, parameters: list[Any]) -> str:
        return f"AND c.document->'generation'->>'provider' IS DISTINCT FROM {_bind(parameters, ReviewedExcerptModule.PROVIDER)}"

    def place_conditions(self, parameters: list[Any]) -> list[str]:
        return []


@dataclass(frozen=True)
class RelatedReviewChunks:
    min_similarity: float
    exclude_place_ids: tuple[int, ...]

    def chunk_sql(self, parameters: list[Any]) -> str:
        return (f"AND c.document->'generation'->>'provider' = {_bind(parameters, ReviewedExcerptModule.PROVIDER)} "
                f"AND c.document->'generation'->>'aspect' = ANY({_bind(parameters, [topic.value for topic in VISIT_TOPICS])}::text[])")

    def place_conditions(self, parameters: list[Any]) -> list[str]:
        return [
            # 후기가 없는 장소는 장소 벡터로 대신 비교되므로 뺀다.
            "evidence IS NOT NULL",
            f"1 - (retrieval_embedding <=> $1::vector) >= {_bind(parameters, self.min_similarity)}::float8",
            f"place_id <> ALL({_bind(parameters, list(self.exclude_place_ids))}::bigint[])",
        ]


class CandidateSelection(Protocol):
    def supports(self, mode: CandidateMode, observation: ObservationFilter | None) -> bool: ...

    async def execute(self, search: Any, payload: dict[str, Any], vector: str) -> list[dict[str, Any]]: ...


class NearestChunkSelection:
    def supports(self, mode: CandidateMode, observation: ObservationFilter | None) -> bool:
        # 관찰 조건이 있는 검색은 조건에 맞는 근거로만 후보를 뽑아야 한다.
        return mode == CandidateMode.NEAREST_CHUNK or observation is not None

    async def execute(self, search: Any, payload: dict[str, Any], vector: str) -> list[dict[str, Any]]:
        return await search._retrieve_candidates(payload, vector)


class BaseThenReviewSelection:
    def supports(self, mode: CandidateMode, observation: ObservationFilter | None) -> bool:
        return mode == CandidateMode.BASE_THEN_REVIEW and observation is None

    async def execute(self, search: Any, payload: dict[str, Any], vector: str) -> list[dict[str, Any]]:
        base = await search._retrieve_candidates(payload, vector, BaseChunks())
        related = RelatedReviewChunks(search.review_min_similarity, tuple(place["place_id"] for place in base))
        return base + await search._retrieve_candidates(payload, vector, related, MAX_REVIEW_CANDIDATES)


CANDIDATE_SELECTIONS: tuple[CandidateSelection, ...] = (NearestChunkSelection(), BaseThenReviewSelection())


def resolve_candidate_selection(mode: CandidateMode, observation: ObservationFilter | None) -> CandidateSelection:
    matches = [strategy for strategy in CANDIDATE_SELECTIONS if strategy.supports(mode, observation)]
    if len(matches) != 1:
        raise ValueError("후보를 뽑는 방식은 정확히 하나여야 합니다")
    return matches[0]
