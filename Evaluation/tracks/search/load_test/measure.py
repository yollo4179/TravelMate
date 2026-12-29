"""합성 DB에서 추천 검색의 DB 시간과 장소 단위 상위 30곳 일치율을 잰다.

방식
  current  지금 운영 코드의 SQL 그대로
  compact  좁은 표(place_chunk_vectors)로 장소 30곳을 정확히 고른 뒤, 그 30곳만 운영 SQL로 상세를 붙인다
  H1~H3    30곳을 HNSW 반복 검색으로 고르는 것만 다르다. 결과를 보기 전에 이 세 가지로 고정했다
일치율의 기준은 언제나 원래 정밀도(vector) 청크 벡터를 모두 비교한 정확한 검색이다.

  python measure.py truth  <질문 벡터 JSON> <기준 JSON>
  python measure.py warm   <질문 벡터 JSON> <기준 JSON> <결과 JSONL>   이미 잰 (시나리오, 방식)은 건너뛴다
  python measure.py first  <질문 벡터 JSON> <방식> <시나리오 번호>     DB를 막 다시 켠 뒤 한 번만 재고 ms를 출력
환경변수: LOAD_DATABASE_URL, LOAD_CENTERS([[이름, 위도, 경도], ...]), LOAD_RADII(기본 500,2000,20000), LOAD_NATIONWIDE(0이면 전국 제외),
         LOAD_METHODS(쉼표로 구분, 기본은 전부), LOAD_VECTOR_TABLE(기본 place_chunk_vectors, 유사도를 바꾼 표를 잴 때 지정)
"""
from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
import json
import os
import statistics
import sys
import time
import types
from typing import Any

import asyncpg

for module, attribute in (("app.embedder", "embedder"), ("app.reranker", "reranker")):
    sys.modules[module] = types.SimpleNamespace(**{attribute: types.SimpleNamespace(device="none")})
from app import recommendation_search  # noqa: E402
from app.contextual.metadata_filter import PlaceMetadataFilter  # noqa: E402

TOP_K = recommendation_search.RETRIEVE_TOP_K
CENTERS = json.loads(os.environ["LOAD_CENTERS"])
SCENARIOS = [(name, (latitude, longitude), radius) for name, latitude, longitude in CENTERS for radius in map(int, os.environ.get("LOAD_RADII", "500,2000,20000").split(","))]
if os.environ.get("LOAD_NATIONWIDE", "1") == "1":
    SCENARIOS.append(("전국", None, None))
VECTOR_TABLE = os.environ.get("LOAD_VECTOR_TABLE", "place_chunk_vectors")
SLOW_QUERY_LIMIT = 20      # 지금 운영 방식의 전국 검색은 한 번에 수 초라 질문을 줄인다


@dataclass(frozen=True)
class HnswSetting:
    ef_search: int
    chunk_limit: int
    max_scan_tuples: int


HNSW_SETTINGS = {"H1": HnswSetting(400, 300, 20_000), "H2": HnswSetting(1000, 300, 100_000), "H3": HnswSetting(1000, 3000, 200_000)}
Search = Callable[[dict[str, Any], str], Awaitable[list[int]]]


class SelectedPlaces:
    """이미 고른 30곳만 운영 SQL에 넘기는 조건. PlaceMetadataFilter 자리에 끼운다."""

    def __init__(self, place_ids: list[int]) -> None:
        self.conditions, self.parameters = ("place_id = ANY($2::bigint[])",), (place_ids,)


def filters_for(center: tuple[float, float] | None, radius: int | None) -> dict[str, Any]:
    if center is None:
        return {}
    return {"area": {"type": "CIRCLE", "center": {"lat": center[0], "lon": center[1]}, "radius_meters": radius}}


def exact_sql(metadata: PlaceMetadataFilter, vectors: str, vector_type: str) -> str:
    return f"""WITH eligible AS MATERIALIZED (SELECT place_id FROM place_embeddings WHERE {' AND '.join(metadata.conditions)})
        SELECT place_id FROM eligible JOIN {vectors} v USING (place_id)
        GROUP BY place_id ORDER BY min(v.embedding <=> $1::{vector_type}), place_id LIMIT {TOP_K}"""


FULL_PRECISION = """(SELECT a.place_id, c.embedding FROM place_active_chunks a
    JOIN retrieval_chunk_contexts c USING (chunk_id, context_version) WHERE a.role = 'subject')"""


class Searches:
    def __init__(self, pool: asyncpg.Pool) -> None:
        self.pool = pool
        self.production = recommendation_search.RecommendationSearch(pool)

    async def current(self, filters: dict[str, Any], vector: str) -> list[int]:
        eligible = await self.production._eligible_place_ids({"filters": filters})
        rows = await self.production._retrieve_candidates({"filters": filters, "eligible_place_ids": eligible}, vector) if eligible else []
        return [row["place_id"] for row in rows]

    async def truth(self, filters: dict[str, Any], vector: str) -> list[int]:
        metadata = PlaceMetadataFilter.build(filters, offset=1)
        return [row[0] for row in await self.pool.fetch(exact_sql(metadata, FULL_PRECISION, "vector"), vector, *metadata.parameters)]

    async def with_details(self, place_ids: list[int], vector: str) -> list[int]:
        original = recommendation_search.PlaceMetadataFilter
        recommendation_search.PlaceMetadataFilter = types.SimpleNamespace(build=lambda filters, offset: SelectedPlaces(place_ids))
        try:
            rows = await self.production._retrieve_candidates({"filters": {}}, vector) if place_ids else []
        finally:
            recommendation_search.PlaceMetadataFilter = original
        return [row["place_id"] for row in rows]

    async def compact(self, filters: dict[str, Any], vector: str) -> list[int]:
        metadata = PlaceMetadataFilter.build(filters, offset=1)
        async with self.pool.acquire() as connection, connection.transaction(readonly=True):
            await connection.execute("SET LOCAL jit = off")
            rows = await connection.fetch(exact_sql(metadata, VECTOR_TABLE, "halfvec"), vector, *metadata.parameters)
        return await self.with_details([row[0] for row in rows], vector)

    def hnsw(self, setting: HnswSetting) -> Search:
        async def search(filters: dict[str, Any], vector: str) -> list[int]:
            metadata = PlaceMetadataFilter.build(filters, offset=1)
            query = f"""
                WITH nearest AS MATERIALIZED (
                    SELECT v.place_id, v.embedding <=> $1::halfvec AS distance
                    FROM {VECTOR_TABLE} v JOIN place_embeddings p USING (place_id)
                    WHERE {' AND '.join(metadata.conditions)}
                    ORDER BY v.embedding <=> $1::halfvec LIMIT {setting.chunk_limit}
                )
                SELECT place_id FROM nearest GROUP BY place_id ORDER BY min(distance), place_id LIMIT {TOP_K}"""
            # HNSW 순서대로 읽는 계획만 남긴다. 그러지 않으면 반경 검색에서 다른 계획을 골라 HNSW를 재지 못한다.
            disabled = "".join(f"SET LOCAL enable_{plan} = off;" for plan in ("sort", "seqscan", "bitmapscan", "material", "hashjoin", "mergejoin"))
            async with self.pool.acquire() as connection, connection.transaction(readonly=True):
                await connection.execute(f"""SET LOCAL jit = off; {disabled} SET LOCAL hnsw.iterative_scan = relaxed_order;
                    SET LOCAL hnsw.ef_search = {setting.ef_search}; SET LOCAL hnsw.max_scan_tuples = {setting.max_scan_tuples}""")
                rows = await connection.fetch(query, vector, *metadata.parameters)
            return await self.with_details([row[0] for row in rows], vector)
        return search

    def methods(self) -> dict[str, Search]:
        available = {"current": self.current, "compact": self.compact, **{name: self.hnsw(setting) for name, setting in HNSW_SETTINGS.items()}}
        wanted = os.environ.get("LOAD_METHODS", ",".join(available)).split(",")
        return {name: available[name] for name in wanted}


def percentile(values: list[float], share: int) -> float:
    ordered = sorted(values)
    return round(ordered[-(-len(ordered) * share // 100) - 1], 1)


async def timed(call: Awaitable[list[int]]) -> tuple[float, list[int]]:
    started = time.perf_counter()
    result = await call
    return (time.perf_counter() - started) * 1000, result


async def make_truth(searches: Searches, vectors: list[str], path: str) -> None:
    truth = []
    for name, center, radius in SCENARIOS:
        filters = filters_for(center, radius)
        truth.append([await searches.truth(filters, vector) for vector in vectors])
        # 기준이 운영 코드의 결과와 같은지 앞의 세 질문으로 확인한다.
        same = [await searches.current(filters, vector) == expected for vector, expected in zip(vectors[:3], truth[-1])]
        print(name, radius, "운영 결과와 같음", same, flush=True)
    json.dump(truth, open(path, "w"))


async def measure_warm(searches: Searches, vectors: list[str], truth: list[list[list[int]]], path: str) -> None:
    done = {(row["scenario"], row["radius"], row["method"]) for row in map(json.loads, open(path, encoding="utf-8"))} if os.path.exists(path) else set()
    for (name, center, radius), expected in zip(SCENARIOS, truth):
        filters = filters_for(center, radius)
        places = len(await searches.production._eligible_place_ids({"filters": filters}))
        for method, search in searches.methods().items():
            if (name, radius, method) in done:
                continue
            count = SLOW_QUERY_LIMIT if method == "current" and center is None else len(vectors)
            for vector in vectors[:count]:      # 같은 질문을 먼저 한 번씩 돌려 캐시를 채운다
                await search(filters, vector)
            times, overlaps, missing = [], [], 0
            for vector, answer in list(zip(vectors, expected))[:count]:
                elapsed, found = await timed(search(filters, vector))
                times.append(elapsed)
                overlaps.append(len(set(found) & set(answer)) / len(answer))
                missing += len(found) < len(answer)
            row = {"scenario": name, "radius": radius, "places": places, "method": method, "queries": count, "p50": percentile(times, 50), "p95": percentile(times, 95),
                   "overlap": round(statistics.mean(overlaps), 4), "overlap_min": round(min(overlaps), 3), "short": missing}
            line = json.dumps(row, ensure_ascii=False)
            print(line, flush=True)
            with open(path, "a", encoding="utf-8") as output:
                output.write(line + "\n")


async def main() -> None:
    mode, query_path, *rest = sys.argv[1:]
    vectors = ["[" + ",".join(map(str, vector)) + "]" for vector in json.load(open(query_path, encoding="utf-8")).values()]
    async with asyncpg.create_pool(os.environ["LOAD_DATABASE_URL"], min_size=1, max_size=1) as pool:
        searches = Searches(pool)
        if mode == "truth":
            await make_truth(searches, vectors, rest[0])
        elif mode == "warm":
            await measure_warm(searches, vectors, json.load(open(rest[0])), rest[1])
        else:
            method, index = rest[0], int(rest[1])
            _, center, radius = SCENARIOS[index]
            elapsed, _ = await timed(searches.methods()[method](filters_for(center, radius), vectors[50]))
            print(json.dumps({"scenario": index, "method": method, "first_ms": round(elapsed, 1)}))


if __name__ == "__main__":
    asyncio.run(main())
