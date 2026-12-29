"""반경·제외 조건을 실제 PostGIS SQL로 검사한다.

PLACE_FILTER_TEST_DATABASE_URL에 05-place-legal-district.sql까지 적용된 DB를 준다.
임시 테이블만 만들어 연결이 끝나면 사라지므로 그 DB의 데이터는 바뀌지 않는다.
"""
from __future__ import annotations

from contextlib import asynccontextmanager
import json
import os
from pathlib import Path
import sys
import types
import unittest
import uuid
from collections.abc import AsyncIterator
from typing import Any
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

DATABASE_URL = os.environ.get("PLACE_FILTER_TEST_DATABASE_URL")
CENTER = (37.5663, 126.9779)
FIRST_ID = 9_000_001    # 실제 장소의 청크와 이어지지 않는 번호


def vector(similarity: float) -> str:
    """첫 축과의 코사인 유사도가 similarity인 단위 벡터."""
    return str([similarity, (1 - similarity ** 2) ** .5] + [0.0] * 1022)


class SingleConnectionPool:
    """임시 테이블은 만든 연결에서만 보이므로 같은 연결을 계속 돌려준다."""

    def __init__(self, connection: Any) -> None:
        self.connection = connection

    @asynccontextmanager
    async def acquire(self) -> AsyncIterator[Any]:
        yield self.connection


class TraceableFiltersTests(unittest.TestCase):
    def test_center_is_left_out_because_it_can_be_the_users_location(self) -> None:
        stubs = {f"app.{name}": types.SimpleNamespace(**{name: None}) for name in ("embedder", "reranker")}
        with patch.dict(sys.modules, stubs):
            from app.recommendation_search import _traceable_filters
        area = {"type": "CIRCLE", "center": {"lat": CENTER[0], "lon": CENTER[1]}, "radius_meters": 1000}
        self.assertEqual(_traceable_filters({"region": "서울", "area": area}),
                         {"region": "서울", "area": {"type": "CIRCLE", "radius_meters": 1000}})
        self.assertEqual(_traceable_filters({"area": None}), {"area": None})


@unittest.skipUnless(DATABASE_URL, "PostGIS 시험 DB를 명시해야 실행")
class PlaceFilterPostgresTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self) -> None:
        import asyncpg
        # 모델을 올리지 않고 SQL만 검사한다.
        stubs = {f"app.{name}": types.SimpleNamespace(**{name: None}) for name in ("embedder", "reranker")}
        with patch.dict(sys.modules, stubs):
            from app.recommendation_search import RecommendationSearch
        self.connection = await asyncpg.connect(DATABASE_URL)
        self.addAsyncCleanup(self.connection.close)
        await self.connection.execute(
            "CREATE TEMP TABLE place_embeddings (LIKE public.place_embeddings INCLUDING DEFAULTS INCLUDING GENERATED)")
        self.search = RecommendationSearch(SingleConnectionPool(self.connection))

    async def add_place(self, offset: int, meters: float | None, similarity: float = .5, parent: int | None = None,
                        district_code: str | None = None) -> int:
        """기준점에서 북동쪽으로 meters만큼 떨어진 장소를 넣는다. None이면 좌표가 없는 장소다."""
        place_id = FIRST_ID + offset
        await self.connection.execute("""
            INSERT INTO place_embeddings (place_id, source_version, latest_seen_version, name, latitude, longitude, embedding, parent_place_id,
                                          region, city, legal_district_code)
            SELECT $1, 1, 1, '시험 장소', ST_Y(point), ST_X(point), $5::vector, $6, '서울', '성동', $7
            FROM (SELECT ST_Project(ST_SetSRID(ST_MakePoint($3, $2), 4326)::geography, $4::float8, radians(45))::geometry AS point) projected
        """, place_id, *CENTER, meters, vector(similarity), parent, district_code)
        return place_id

    async def find(self, radius: int = 1000, **filters: Any) -> list[int]:
        area = {"center": {"lat": CENTER[0], "lon": CENTER[1]}, "radius_meters": radius}
        rows = await self.search._retrieve_candidates({"filters": {"area": area, **filters}}, vector(1.0))
        return [row["place_id"] for row in rows]

    async def test_includes_999m_and_excludes_1001m(self) -> None:
        inside = await self.add_place(0, 999)
        await self.add_place(1, 1001)
        self.assertEqual(await self.find(1000), [inside])

    async def test_most_similar_place_outside_range_is_excluded(self) -> None:
        await self.add_place(0, 1500, similarity=.99)
        inside = await self.add_place(1, 500, similarity=.3)
        self.assertEqual(await self.find(1000), [inside])

    async def test_place_ranked_100th_overall_is_found_when_it_is_the_only_one_in_range(self) -> None:
        for offset in range(99):
            await self.add_place(offset, 5000, similarity=.9)
        inside = await self.add_place(99, 500, similarity=.3)
        self.assertEqual(await self.find(1000), [inside])

    async def test_place_without_coordinates_is_excluded_from_range_search(self) -> None:
        await self.add_place(0, None)
        self.assertEqual(await self.find(20000), [])

    async def test_excluding_a_parent_also_excludes_its_children_only(self) -> None:
        parent = await self.add_place(0, 100)
        await self.add_place(1, 100, parent=parent)
        neighbor = await self.add_place(2, 100)
        self.assertEqual(await self.find(exclude_place_ids=[parent]), [neighbor])

    async def test_excluding_a_child_keeps_its_parent(self) -> None:
        parent = await self.add_place(0, 100)
        child = await self.add_place(1, 100, parent=parent)
        self.assertEqual(await self.find(exclude_place_ids=[child]), [parent])

    async def test_district_codes_decide_the_region_even_when_the_stored_name_is_outdated(self) -> None:
        jongno = await self.add_place(0, 100, district_code="11110")
        yeongdeungpo = await self.add_place(1, 100, district_code="11560")
        await self.add_place(2, 100)
        self.assertEqual(await self.find(region="서울", city="종로", legal_district_codes=["11110"]), [jongno])
        self.assertCountEqual(await self.find(legal_district_codes=["11110", "11560"]), [jongno, yeongdeungpo])

    async def test_region_name_is_still_compared_when_no_code_is_sent(self) -> None:
        place = await self.add_place(0, 100)
        self.assertEqual(await self.find(city="성동"), [place])
        self.assertEqual(await self.find(city="종로"), [])

    async def add_chunk(self, place_id: int, slot: int, similarity: float, generation: dict[str, str]) -> None:
        chunk_id, source_id = uuid.uuid4(), uuid.uuid4()
        document = {"chunk_id": str(chunk_id), "context_text": "", "chunk_text": "", "generation": generation}
        await self.connection.execute(
            "INSERT INTO retrieval_chunk_contexts (chunk_id, context_version, document, embedding) VALUES ($1, 'v1', $2::jsonb, $3::vector)",
            chunk_id, json.dumps(document), vector(similarity))
        await self.connection.execute("INSERT INTO retrieval_chunks VALUES ($1, $2, 'v1', 0, 1, 'test', 'x')", chunk_id, source_id)
        await self.connection.execute("INSERT INTO retrieval_source_versions VALUES ($1, 'v1', '{}', now())", source_id)
        await self.connection.execute("INSERT INTO place_active_chunks VALUES ($1, $2, $3, 'v1', 'subject')", place_id, slot, chunk_id)

    async def test_related_reviews_add_places_without_pushing_out_base_candidates(self) -> None:
        from app import recommendation_search
        from app.contextual import candidate_selection
        for table in ("place_active_chunks", "retrieval_chunk_contexts", "retrieval_chunks", "retrieval_source_versions"):
            await self.connection.execute(f"CREATE TEMP TABLE {table} (LIKE public.{table} INCLUDING DEFAULTS)")
        # (기본 설명 유사도, 후기 유사도)
        similarities = [(.9, None), (.8, .99), (.1, .7), (.1, .6), (.1, .55), (.1, .53), (.2, None)]
        places = []
        for offset, (base, review) in enumerate(similarities):
            places.append(await self.add_place(offset, 100, similarity=base))
            await self.add_chunk(places[-1], 1, base, {"provider": "template"})
            if review:
                await self.add_chunk(places[-1], 2, review, {"provider": "reviewed-excerpt", "aspect": "visit_atmosphere"})
        self.search.review_min_similarity = .54
        selection = candidate_selection.resolve_candidate_selection(candidate_selection.CandidateMode.BASE_THEN_REVIEW, None)

        async def select(review_limit: int) -> list[int]:
            with (patch.object(recommendation_search, "RETRIEVE_TOP_K", 2),
                  patch.object(candidate_selection, "MAX_REVIEW_CANDIDATES", review_limit)):
                return [row["place_id"] for row in await selection.execute(self.search, {"filters": {}}, vector(1.0))]
        self.assertEqual(await select(15), places[:5])
        self.assertEqual(await select(2), places[:4])


if __name__ == "__main__":
    unittest.main()
