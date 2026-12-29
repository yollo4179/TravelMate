"""전국 규모 부하 시험용 합성 장소·청크를 만든다.

벡터는 실제 BGE-M3 청크 벡터(장소 445곳, 4,390개)를 변형해 만든다. 장소마다 실제 장소 하나를 골라 그 청크 10개를 가져오고,
서로 다른 두 실제 청크의 차이를 장소 공통으로 한 번, 청크마다 한 번 더한다. 그래서 같은 벡터는 생기지 않는다.
변형 크기는 일치율을 보기 전에 정했다. 5만 곳에서 다른 장소 최근접 유사도가 실제 추세의 연장값(약 0.82)에,
같은 장소 최근접 유사도가 실제 값(0.93)에 가깝게 나오는 크기다. 이름·좌표·본문은 모두 가짜다.

환경변수: LOAD_DATABASE_URL(합성 전용 DB, 비어 있어야 함), REAL_VECTORS(실제 벡터 npz: vectors, places)
"""
from __future__ import annotations

import asyncio
import json
import os
import struct
import time
import uuid

import asyncpg
import numpy as np

DIMENSION = 1024
PLACE_COUNT = int(os.environ.get("LOAD_PLACES", "50000"))
CHUNKS_PER_PLACE = 10
PLACE_NOISE = .7      # 장소 공통 변형 크기
CHUNK_NOISE = .3      # 청크별 변형 크기
BATCH_PLACES = 500
SEED = 20261226
CATEGORIES = ("관광지", "문화시설", "축제공연행사", "레포츠", "숙박", "쇼핑", "음식점")
# TourAPI 2026-12-26 조회 기준 서울의 분류별 등록 수. 분류가 한쪽에 몰린 실제 모습을 따른다.
CATEGORY_WEIGHTS = np.array([773, 591, 192, 125, 321, 4387, 1827], dtype=float)
# (이름, 위도, 경도, 장소 비율, 도심 반경 km). 서울 비율은 TourAPI 서울 8,216건 / 전국 53,544건에서 왔다.
CITIES = (
    ("서울", 37.5555, 126.9850, .155, 7), ("부산", 35.1600, 129.0700, .060, 7), ("대구", 35.8690, 128.6000, .030, 5),
    ("인천", 37.4560, 126.7050, .035, 6), ("광주", 35.1550, 126.8900, .020, 5), ("대전", 36.3500, 127.3850, .025, 5),
    ("울산", 35.5400, 129.3200, .015, 5), ("제주", 33.4990, 126.5310, .040, 5), ("서귀포", 33.2530, 126.5600, .030, 5),
    ("경주", 35.8400, 129.2150, .025, 4), ("전주", 35.8200, 127.1480, .020, 3), ("강릉", 37.7650, 128.8960, .020, 4),
    ("속초", 38.2040, 128.5910, .015, 3), ("여수", 34.7500, 127.6900, .015, 4), ("수원", 37.2800, 127.0150, .020, 4),
)
CITY_NOISE_SHARE = .4      # 도시 안에서 번화가 밖에 흩어진 비율
TOWN_SHARE = .25           # 중소 도시
# 나머지는 전국에 고르게 흩어진 한산한 지역


def vector_encoder(values: np.ndarray) -> bytes:
    return struct.pack(">HH", DIMENSION, 0) + values.astype(">f4").tobytes()


async def connect(url: str) -> asyncpg.Connection:
    connection = await asyncpg.connect(url)
    await connection.set_type_codec("vector", schema="public", format="binary", encoder=vector_encoder,
                                    decoder=lambda raw: np.frombuffer(raw, dtype=">f4", offset=4).astype(np.float32))
    return connection


class VectorFactory:
    """실제 청크 벡터를 변형해 장소 단위로 합성 벡터를 만든다."""

    def __init__(self, path: str, random: np.random.Generator) -> None:
        archive = np.load(path)
        self.vectors, self.random = archive["vectors"], random
        self.chunks_by_place = [np.flatnonzero(archive["places"] == place) for place in np.unique(archive["places"])]

    def difference(self, *shape: int) -> np.ndarray:
        """서로 다른 두 실제 청크의 차이. 같은 청크를 고르면 변형이 0이 되므로 항상 다른 번호를 쓴다."""
        first = self.random.integers(0, len(self.vectors), shape)
        second = (first + self.random.integers(1, len(self.vectors), shape)) % len(self.vectors)
        return (self.vectors[first] - self.vectors[second]) / 2 ** .5

    def make(self, count: int) -> tuple[np.ndarray, np.ndarray]:
        """(장소 벡터, 장소별 청크 벡터)"""
        bases = [self.chunks_by_place[index] for index in self.random.integers(0, len(self.chunks_by_place), count)]
        picked = np.stack([self.random.choice(base, CHUNKS_PER_PLACE, replace=len(base) < CHUNKS_PER_PLACE) for base in bases])
        shared = PLACE_NOISE * self.difference(count, 1)
        chunks = unit(self.vectors[picked] + shared + CHUNK_NOISE * self.difference(count, CHUNKS_PER_PLACE))
        descriptions = self.vectors[[base[0] for base in bases]]
        return unit(descriptions + shared[:, 0] + CHUNK_NOISE * self.difference(count)), chunks


def make_coordinates(random: np.random.Generator) -> np.ndarray:
    counts = [round(PLACE_COUNT * share) for *_, share, _ in CITIES]
    points = []
    for (_, latitude, longitude, _, radius), count in zip(CITIES, counts):
        hotspots = random.normal(0, radius / 2, (12, 2))
        weights = 1 / np.arange(1, 13)
        chosen = random.choice(12, count, p=weights / weights.sum())
        near_hotspot = hotspots[chosen] + random.normal(0, .35, (count, 2))
        offset = np.where(random.random((count, 1)) < CITY_NOISE_SHARE, random.normal(0, radius / 1.5, (count, 2)), near_hotspot)
        points.append(np.column_stack([latitude + offset[:, 0] / 111, longitude + offset[:, 1] / 88]))
    town_count = round(PLACE_COUNT * TOWN_SHARE)
    towns = np.column_stack([random.uniform(34.6, 38.0, 150), random.uniform(126.6, 129.2, 150)])
    offset = random.normal(0, 1.5, (town_count, 2)) / (111, 88)
    points.append(towns[random.integers(0, 150, town_count)] + offset)
    rural_count = PLACE_COUNT - sum(counts) - town_count
    points.append(np.column_stack([random.uniform(34.4, 38.2, rural_count), random.uniform(126.4, 129.3, rural_count)]))
    return random.permutation(np.concatenate(points))


def unit(values: np.ndarray) -> np.ndarray:
    return values / np.linalg.norm(values, axis=-1, keepdims=True)


async def main() -> None:
    random = np.random.default_rng(SEED)
    factory = VectorFactory(os.environ["REAL_VECTORS"], random)
    connection = await connect(os.environ["LOAD_DATABASE_URL"])
    if await connection.fetchval("SELECT count(*) FROM place_embeddings"):
        raise SystemExit("합성 DB가 비어 있지 않습니다. 실제 데이터와 섞이지 않게 멈춥니다.")
    coordinates = make_coordinates(random)
    categories = random.choice(CATEGORIES, PLACE_COUNT, p=CATEGORY_WEIGHTS / CATEGORY_WEIGHTS.sum())
    started = time.perf_counter()
    filler = "합성 후기 문장입니다. " * 30
    for first in range(0, PLACE_COUNT, BATCH_PLACES):
        size = min(BATCH_PLACES, PLACE_COUNT - first)
        place_vectors, chunk_vectors = factory.make(size)
        places, sources, chunks, contexts, active = [], [], [], [], []
        for index in range(size):
            place_id = first + index + 1
            latitude, longitude = map(float, coordinates[first + index])
            places.append((place_id, 1, 1, f"합성 장소 {place_id}", filler[:427], "합성", None, str(categories[first + index]), latitude, longitude, place_vectors[index]))
            for slot in range(1, CHUNKS_PER_PLACE + 1):
                chunk_id, source_id = uuid.UUID(bytes=random.bytes(16)), uuid.UUID(bytes=random.bytes(16))
                document = {"title": f"합성 장소 {place_id}", "chunk_id": str(chunk_id), "chunk_text": filler[:395], "context_text": filler[:150], "source_type": "web", "relations": [],
                            "place_refs": [{"role": "subject", "place_id": place_id}]}
                sources.append((source_id, "1", json.dumps({"text": filler[:395], "metadata": {}}, ensure_ascii=False)))
                chunks.append((chunk_id, source_id, "1", 0, 395, "load-test", filler[:395]))
                contexts.append((chunk_id, "1", json.dumps(document, ensure_ascii=False), chunk_vectors[index, slot - 1]))
                active.append((place_id, slot, chunk_id, "1", "subject"))
        for table, columns, records in (
            ("place_embeddings", ("place_id", "source_version", "latest_seen_version", "name", "description", "region", "city", "category", "latitude", "longitude", "embedding"), places),
            ("retrieval_source_versions", ("source_id", "source_version", "document"), sources),
            ("retrieval_chunks", ("chunk_id", "source_id", "source_version", "start_offset", "end_offset", "splitter_version", "chunk_text"), chunks),
            ("retrieval_chunk_contexts", ("chunk_id", "context_version", "document", "embedding"), contexts),
            ("place_active_chunks", ("place_id", "slot", "chunk_id", "context_version", "role"), active),
        ):
            await connection.copy_records_to_table(table, records=records, columns=columns)
        if first % 5000 == 0:
            print(f"{first + size:,}곳 {time.perf_counter() - started:.0f}초", flush=True)
    await connection.close()


if __name__ == "__main__":
    asyncio.run(main())
