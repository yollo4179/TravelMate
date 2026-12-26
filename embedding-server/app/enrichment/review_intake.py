"""사람이 저장하기로 정한 방문 후기 인용만 청크 입력으로 바꾼다. LLM이 쓴 설명과 조건은 읽지 않는다."""
from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass
from enum import StrEnum
from typing import Any

from app.contextual.contracts import CaptureScope, SourceType
from app.contextual.excerpts import VISIT_TOPICS, ChunkAspect, ExcerptIntake, ExcerptVersion


class ReviewDecision(StrEnum):
    STORE = "store"
    HOLD = "hold"
    EXCLUDE = "exclude"


@dataclass(frozen=True)
class ReviewedQuote:
    place_id: int
    url: str
    quote: str
    decision: ReviewDecision
    reviewer: str
    topic: ChunkAspect | None = None
    published_at: str | None = None

    def __post_init__(self) -> None:
        if self.decision == ReviewDecision.STORE and self.topic not in VISIT_TOPICS:
            raise ValueError("저장할 후기에는 고정 주제가 하나 필요합니다")

    @classmethod
    def from_mapping(cls, row: dict[str, Any]) -> ReviewedQuote:
        return cls(
            place_id=int(row["place_id"]),
            url=row["url"],
            quote=normalize_whitespace(row["quote"]),
            decision=ReviewDecision(row["decision"]),
            reviewer=row["reviewer"],
            topic=ChunkAspect(row["topic"]) if row.get("topic") else None,
            published_at=row.get("published_at"),
        )


def normalize_whitespace(text: str) -> str:
    return " ".join(text.split())


def build_review_intakes(
    place_id: int,
    place_name: str,
    sources: list[dict[str, Any]],
    reviewed_quotes: list[ReviewedQuote],
) -> list[ExcerptIntake]:
    quotes_by_url: dict[str, list[ReviewedQuote]] = defaultdict(list)
    for reviewed in reviewed_quotes:
        if reviewed.place_id != place_id:
            raise ValueError("다른 장소의 후기가 섞여 있습니다")
        if reviewed.decision == ReviewDecision.STORE:
            quotes_by_url[reviewed.url].append(reviewed)
    return [
        ExcerptIntake.from_mapping({
            "version": ExcerptVersion.REVIEWED_V1,
            "source": {
                "source_type": SourceType.WEB,
                "title": next((source["title"] for source in sources if source["url"] == url and source.get("title")), place_name),
                # 같은 글이 여러 번 발췌되어 있다. 인용이 없거나 두 번 나오면 저장 단계에서 실패한다.
                "text": max(
                    (normalize_whitespace(source["snippet"]) for source in sources if source["url"] == url),
                    key=len,
                ),
                "metadata": {
                    "source_url": url,
                    "capture_scope": CaptureScope.EXCERPT,
                    "published_at": quotes[0].published_at,
                },
            },
            "excerpts": [
                {
                    "quote": reviewed.quote,
                    "subject_place_id": place_id,
                    "aspect": reviewed.topic,
                    "context": place_name,
                    "reviewer": reviewed.reviewer,
                }
                for reviewed in quotes
            ],
        })
        for url, quotes in quotes_by_url.items()
    ]
