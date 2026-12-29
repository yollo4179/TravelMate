from __future__ import annotations

from typing import Any, Protocol

from app.enrichment.contracts import ExistingPlace
from .contracts import CaptureScope, PlaceRole, SearchChunk, SourceDocument, SourceType
from .contracts import SPLITTER_VERSION
from .splitting import split_document
# Re-exported so existing imports keep the same selection entry point.
from .selection import is_reviewed_excerpt, select_active  # noqa: F401


class SourceStrategy(Protocol):
    def is_applicable(self, source: dict[str, Any]) -> bool: ...
    def normalize(self, source: dict[str, Any]) -> SourceDocument: ...


class TourApiStrategy:
    def is_applicable(self, source: dict[str, Any]) -> bool:
        return source.get("source_type") == SourceType.TOURAPI

    def normalize(self, source: dict[str, Any]) -> SourceDocument:
        return SourceDocument.from_mapping(source)


class AccountStrategy:
    def is_applicable(self, source: dict[str, Any]) -> bool:
        return source.get("source_type") in (SourceType.BLOG, SourceType.REVIEW, SourceType.WEB)

    def normalize(self, source: dict[str, Any]) -> SourceDocument:
        return SourceDocument.from_mapping(source)


SOURCE_STRATEGIES: tuple[SourceStrategy, ...] = (TourApiStrategy(), AccountStrategy())


def normalize_source(source: dict[str, Any]) -> SourceDocument:
    matches = [strategy for strategy in SOURCE_STRATEGIES if strategy.is_applicable(source)]
    if len(matches) != 1:
        raise ValueError("Exactly one source strategy must match")
    return matches[0].normalize(source)


def split_source(source: SourceDocument, size: int = 800, *, splitter_version: str = SPLITTER_VERSION) -> list[tuple[int, int]]:
    return split_document(source, size, splitter_version)


def tourapi_chunks(place: ExistingPlace) -> list[SearchChunk]:
    if not place.description or not place.description.strip():
        return []
    source = normalize_source({
        "source_type": SourceType.TOURAPI, "title": place.name, "text": place.description,
        "metadata": {"tour_content_id": place.tour_content_id or f"place:{place.place_id}",
                     "field": "description", "capture_scope": CaptureScope.FIELD,
                     "place_fingerprint": place.source_fingerprint},
    })
    return [SearchChunk(source, start, end, f"{place.name}. TourAPI 장소 설명의 일부이다.",
                        [{"place_id": place.place_id, "role": PlaceRole.SUBJECT}],
                        {"provider": "template", "model": None, "prompt_version": "tourapi-context-v1"})
            for start, end in split_source(source)]


def index_embedding_inputs(place: ExistingPlace, chunks: list[SearchChunk]) -> tuple[list[str], int]:
    """기본 벡터가 출발지의 관찰 문장이나 방문 후기로 바뀌지 않도록 한다."""
    texts = [chunk.embedding_text for chunk in chunks]
    subject_index = next((index for index, chunk in enumerate(chunks) if place.place_id in chunk.subject_place_ids and not is_reviewed_excerpt(chunk)), None)
    if subject_index is not None:
        return texts, subject_index
    texts.append(f"{place.name}. {place.description or ''}".strip())
    return texts, len(texts) - 1
