from __future__ import annotations

from collections import Counter
from contextlib import redirect_stderr
import io
import json
from pathlib import Path
import sys
from typing import Any
import unittest
from unittest.mock import patch
from uuid import uuid4

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from app.enrichment.review_candidates import ExclusionReason, main, review_candidates
from app.enrichment.review_intake import ReviewDecision, ReviewedQuote, build_review_intakes, normalize_whitespace


def post(body: str, place_id: int = 7, url: str = "https://example.org/visit") -> dict[str, Any]:
    return {"place_id": place_id, "place_name": "구름 정원", "url": url, "title": "구름 정원에서 보낸 하루", "body": body}


class ReviewCandidateTests(unittest.TestCase):
    def test_each_exclusion_is_counted(self) -> None:
        sentences = [
            "구름 정원에서 보낸 하루",
            "# 꽃이 피던 날의 산책 기록",
            "1. 나무 의자가 있는 작은 정원",
            "https://example.org/visit/garden",
            "주소: 서울특별시 가람구 구름로 123-4",
            "전화번호: 02-1234-5678",
            "짧은 문장",
            "가" * 201,
        ]
        excluded: Counter[ExclusionReason] = Counter()
        self.assertEqual(list(review_candidates([post("\n".join(sentences))], [], excluded)), [])
        self.assertEqual(excluded, {
            ExclusionReason.TITLE: 2,
            ExclusionReason.LIST_ITEM: 1,
            ExclusionReason.LINK: 1,
            ExclusionReason.ADDRESS: 1,
            ExclusionReason.PHONE: 1,
            ExclusionReason.TOO_SHORT: 1,
            ExclusionReason.TOO_LONG: 1,
        })

    def test_all_decisions_and_duplicates_are_scoped_to_the_place(self) -> None:
        decided = [
            {"place_id": 7, "quote": f"연못에서 물소리가 들렸던 날은 {decision}였다.", "decision": decision}
            for decision in ReviewDecision
        ]
        quote = "바람이 불 때마다 풍경이 울렸다."
        posts = [
            post("\n".join([*(row["quote"] for row in decided), quote])),
            post(quote.replace(" ", "  "), url="https://example.org/second"),
            post(quote, place_id=8),
        ]
        excluded: Counter[ExclusionReason] = Counter()
        found = list(review_candidates(posts, decided, excluded))
        self.assertEqual([row["place_id"] for row in found], [7, 8])
        self.assertEqual(excluded, {ExclusionReason.DECIDED: 3, ExclusionReason.DUPLICATE: 1})

    def test_boundaries_and_repeated_quotes_in_the_normalized_body(self) -> None:
        repeated = "울타리 옆으로 작은 새들이 모였다."
        body = "\n".join(["가" * 14, "나" * 15, "다" * 200, "라" * 201, repeated, repeated.replace(" ", "\t")])
        excluded: Counter[ExclusionReason] = Counter()
        found = list(review_candidates([post(body)], [], excluded))
        self.assertEqual([len(row["quote"]) for row in found], [15, 200])
        self.assertEqual(excluded, {
            ExclusionReason.TOO_SHORT: 1,
            ExclusionReason.TOO_LONG: 1,
            ExclusionReason.NOT_UNIQUE: 2,
        })

    def test_decimals_and_bold_openings_are_not_list_items(self) -> None:
        body = "7.3km 길을 세 시간 동안 걸었다.\n**구름 정원**에 앉아 쉬었다 왔다."
        excluded: Counter[ExclusionReason] = Counter()
        self.assertEqual(len(list(review_candidates([post(body)], [], excluded))), 2)
        self.assertFalse(excluded)

    def test_original_spacing_context_and_existing_intake(self) -> None:
        quote = "돌다리에서  전망대까지\t걸어서 십 분 걸렸다."
        body = f"출발했다. {quote} 돌아왔다."
        source = {**post(body), "snippet": body}
        del source["body"]
        found, = review_candidates([post("출발했다."), source], [], Counter())
        self.assertEqual(found["quote"], quote)
        self.assertEqual((found["before"], found["after"]), ("출발했다.", "돌아왔다."))
        reviewed = ReviewedQuote.from_mapping({
            **found, "reviewer": "tester", "decision": "store", "topic": "visit_walking",
        })
        intake, = build_review_intakes(7, source["place_name"], [source], [reviewed])
        chunk, = intake.execute().chunks
        self.assertEqual(chunk.source.text[chunk.start:chunk.end], normalize_whitespace(quote))

    def test_jsonl_command_writes_only_candidates_and_counts_to_stderr(self) -> None:
        prefix = Path.cwd() / uuid4().hex
        posts, decisions, output = (prefix.with_suffix(suffix) for suffix in (".posts", ".decisions", ".output"))
        for path in (posts, decisions, output):
            self.addCleanup(path.unlink, missing_ok=True)
        posts.write_text(json.dumps(post("바위 옆에서 맑은 물소리가 들렸다. 짧다.")), encoding="utf-8")
        decisions.write_text("", encoding="utf-8")
        counts = io.StringIO()
        with patch.object(sys, "argv", ["review_candidates", "--input", str(posts), "--decisions", str(decisions),
                                       "--output", str(output)]), redirect_stderr(counts):
            main()
        row = json.loads(output.read_text(encoding="utf-8"))
        self.assertEqual(row["quote"], "바위 옆에서 맑은 물소리가 들렸다.")
        self.assertNotIn("decision", row)
        self.assertEqual(json.loads(counts.getvalue())["too_short"], 1)


if __name__ == "__main__":
    unittest.main()
