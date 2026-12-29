"""오프라인 후보 추출. python -m app.enrichment.review_candidates --input posts.jsonl --decisions decisions.jsonl --output candidates.jsonl

글은 place_id, place_name, url, title, body(또는 기존 snippet)를 받는다.
결정은 place_id, quote, decision을 읽는다. 후보는 quote와 앞뒤 문장 before, after를 남긴다.
"""
from __future__ import annotations

import argparse
from collections import Counter
from collections.abc import Iterable, Iterator
from enum import StrEnum
import json
from pathlib import Path
import re
import sys
from typing import Any

from app.contextual.excerpts import ExcerptConfig
from .review_intake import ReviewDecision, normalize_whitespace

MIN_QUOTE_LENGTH = 15
MAX_QUOTE_LENGTH = ExcerptConfig().max_quote_characters
SENTENCE_END = re.compile(r"(?<=[.!?。！？])\s+")
HEADING = re.compile(r"#{1,6}\s+.+|\*\*.+\*\*|={2,}.+={2,}")
# "7.3km 걸었다"의 소수와 "**굵은 글씨**로 시작한 문장"은 목록이 아니다.
LIST_ITEM = re.compile(r"(?:[-*+](?!\*)|[•·▪▶●○✓☑]|[0-9]+[.)](?!\d)|\(\d+\)|[①-⑳])\s*")
LINK = re.compile(r"(?:링크\s*[:：]?\s*)?(?:https?://|www\.)\S+|\[[^]]+\]\(https?://\S+\)", re.IGNORECASE)
PHONE = re.compile(r"(?:(?:전화(?:번호)?|문의|연락처|tel)\s*[:：]?\s*)?\+?[\d()\s.-]+", re.IGNORECASE)
ADDRESS = re.compile(
    r"(?:주소\s*[:：]?\s*)?(?:\S+\s+){0,5}"
    r"[가-힣\d]+(?:대로|로|길|동|리|가)\s*\d+(?:-\d+)?(?:\s*(?:\([^)]*\)|\d+층|[가-힣]+빌딩))*"
)


class ExclusionReason(StrEnum):
    DECIDED = "decided"
    TOO_SHORT = "too_short"
    TOO_LONG = "too_long"
    TITLE = "title"
    LIST_ITEM = "list_item"
    LINK = "link"
    ADDRESS = "address"
    PHONE = "phone"
    DUPLICATE = "duplicate"
    NOT_UNIQUE = "not_unique"


def _sentences(body: str) -> list[str]:
    # 줄 단위의 제목과 연락처를 다음 문장에 붙이지 않는다.
    sentences = []
    for raw_line in body.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        if LIST_ITEM.match(line) or HEADING.fullmatch(line):
            sentences.append(line)
            continue
        sentences.extend(SENTENCE_END.split(line))
    return sentences


def _exclusion(
    quote: str,
    title: str,
    body: str,
    key: tuple[int, str],
    decided: set[tuple[int, str]],
    emitted: set[tuple[int, str]],
) -> ExclusionReason | None:
    if key in decided:
        return ExclusionReason.DECIDED
    if quote == title or HEADING.fullmatch(quote):
        return ExclusionReason.TITLE
    if LIST_ITEM.match(quote):
        return ExclusionReason.LIST_ITEM
    if LINK.fullmatch(quote):
        return ExclusionReason.LINK
    if ADDRESS.fullmatch(quote):
        return ExclusionReason.ADDRESS
    if PHONE.fullmatch(quote) and sum(character.isdigit() for character in quote) >= 7:
        return ExclusionReason.PHONE
    if len(quote) < MIN_QUOTE_LENGTH:
        return ExclusionReason.TOO_SHORT
    if len(quote) > MAX_QUOTE_LENGTH:
        return ExclusionReason.TOO_LONG
    first = body.find(quote)
    if first < 0 or body.find(quote, first + 1) >= 0:
        return ExclusionReason.NOT_UNIQUE
    if key in emitted:
        return ExclusionReason.DUPLICATE
    return None


def review_candidates(
    posts: Iterable[dict[str, Any]],
    decisions: Iterable[dict[str, Any]],
    excluded: Counter[ExclusionReason],
) -> Iterator[dict[str, Any]]:
    decided: set[tuple[int, str]] = set()
    for decision in decisions:
        ReviewDecision(decision["decision"])
        decided.add((int(decision["place_id"]), normalize_whitespace(decision["quote"])))

    # build_review_intakes는 같은 URL의 발췌 중 공백 정리 후 가장 긴 본문을 쓴다.
    sources: dict[tuple[int, str], tuple[str, str]] = {}
    for post in posts:
        place_id = int(post["place_id"])
        place_name = post["place_name"] if "place_name" in post else post["name"]
        url = post["url"]
        body = post["body"] if "body" in post else post["snippet"]
        title = normalize_whitespace(post["title"] or place_name)
        source_key = (place_id, url)
        previous = sources.get(source_key)
        if previous is None or len(normalize_whitespace(body)) > len(normalize_whitespace(previous[1])):
            sources[source_key] = (title, body)

    emitted: set[tuple[int, str]] = set()
    for (place_id, url), (title, body) in sources.items():
        normalized_body = normalize_whitespace(body)
        sentences = _sentences(body)
        for index, sentence in enumerate(sentences):
            quote = normalize_whitespace(sentence)
            key = (place_id, quote)
            reason = _exclusion(quote, title, normalized_body, key, decided, emitted)
            if reason is not None:
                excluded[reason] += 1
                continue
            emitted.add(key)
            yield {
                "place_id": place_id,
                "url": url,
                "quote": sentence,
                "before": sentences[index - 1] if index else None,
                "after": sentences[index + 1] if index + 1 < len(sentences) else None,
            }


def _read_jsonl(path: Path) -> Iterator[dict[str, Any]]:
    with path.open(encoding="utf-8-sig") as stream:
        for line in stream:
            if line.strip():
                yield json.loads(line)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--decisions", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    excluded: Counter[ExclusionReason] = Counter()
    candidates = review_candidates(_read_jsonl(args.input), _read_jsonl(args.decisions), excluded)
    with args.output.open("x", encoding="utf-8") as stream:
        for candidate in candidates:
            stream.write(json.dumps(candidate, ensure_ascii=False) + "\n")
    print(json.dumps({reason: excluded[reason] for reason in ExclusionReason}), file=sys.stderr)


if __name__ == "__main__":
    main()
