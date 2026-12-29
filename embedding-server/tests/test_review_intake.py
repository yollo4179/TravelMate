from __future__ import annotations

from pathlib import Path
import sys
import unittest

sys.path[:0] = [str(Path(__file__).resolve().parents[1])]
from app.contextual.excerpts import ASPECT_LABELS, VISIT_TOPICS
from app.contextual.pipeline import index_embedding_inputs, tourapi_chunks
from app.enrichment.contracts import ExistingPlace
from app.enrichment.review_intake import ReviewedQuote, build_review_intakes

PLACE_ID = 7
PLACE_NAME = '시험 공원'
URL = 'https://example.org/visit'
QUOTE = '계단이 많아서 힘들었어요.'
SOURCES = [
    {'url': URL, 'title': '다녀온 글', 'snippet': f'입구에서 출발했다.  {QUOTE} 화장실은 깨끗했어요.'},
    {'url': URL, 'title': '다녀온 글', 'snippet': f'{QUOTE} 정상은 좋았다.'},
]


def reviewed(**changes: object) -> ReviewedQuote:
    return ReviewedQuote.from_mapping({
        'place_id': PLACE_ID, 'url': URL, 'quote': QUOTE, 'decision': 'store', 'reviewer': 'tester',
        'topic': 'visit_walking', 'published_at': '2026-05-01', **changes,
    })


class ReviewIntakeTests(unittest.TestCase):
    def test_stored_text_is_only_name_fixed_topic_and_quote(self) -> None:
        intake, = build_review_intakes(PLACE_ID, PLACE_NAME, SOURCES, [
            reviewed(), reviewed(quote='화장실은 깨끗했어요.', topic='visit_facility')])
        chunks = intake.execute().chunks
        self.assertEqual([chunk.embedding_text for chunk in chunks], [
            f'[걷기·계단] {PLACE_NAME}\n\n{QUOTE}', f'[시설·청결] {PLACE_NAME}\n\n화장실은 깨끗했어요.'])
        self.assertEqual(intake.source.metadata['published_at'], '2026-05-01')

    def test_review_never_becomes_the_place_base_vector(self) -> None:
        intake, = build_review_intakes(PLACE_ID, PLACE_NAME, SOURCES, [reviewed()])
        review_chunks = list(intake.execute().chunks)
        for description in ('공식 소개', None):
            place = ExistingPlace(place_id=PLACE_ID, name=PLACE_NAME, description=description)
            texts, primary = index_embedding_inputs(place, review_chunks + tourapi_chunks(place))
            self.assertNotIn(QUOTE, texts[primary])
            self.assertIn(PLACE_NAME, texts[primary])

    def test_held_and_excluded_quotes_are_not_stored(self) -> None:
        self.assertEqual(build_review_intakes(PLACE_ID, PLACE_NAME, SOURCES, [
            reviewed(decision='hold', topic=None), reviewed(decision='exclude', topic=None)]), [])

    def test_unknown_topic_other_place_and_invented_quote_are_rejected(self) -> None:
        self.assertEqual({ASPECT_LABELS[topic] for topic in VISIT_TOPICS}, {
            '분위기', '혼잡도', '경치', '볼거리·체험', '걷기·계단', '주차·접근', '시설·청결', '가격', '응대', '기타'})
        for topic in (None, 'parking', 'free text'):
            with self.assertRaises(ValueError):
                reviewed(topic=topic)
        with self.assertRaises(ValueError):
            build_review_intakes(PLACE_ID, PLACE_NAME, SOURCES, [reviewed(place_id=8)])
        with self.assertRaises(ValueError):
            [intake.execute() for intake in build_review_intakes(PLACE_ID, PLACE_NAME, SOURCES, [reviewed(quote='원문에 없는 말')])]


if __name__ == '__main__':
    unittest.main()
