"""이웃 유사도가 다른 좁은 표를 만들고, 원래 정밀도의 정답을 메모리에서 계산한다(원본 벡터는 저장하지 않는다).

  python similarity_variant.py <표 이름> <장소 공통 변형 크기> <질문 벡터 JSON> <정답 JSON 앞부분>
환경변수: measure.py와 같고 REAL_VECTORS가 더 필요하다. 정답은 measure.py의 SCENARIOS 순서로 쓴다.
"""
from __future__ import annotations

import asyncio
import json
import os
import struct
import sys

import numpy as np

import generate
import measure


def halfvec_encoder(values: np.ndarray) -> bytes:
    return struct.pack(">HH", generate.DIMENSION, 0) + values.astype(">f2").tobytes()


async def main() -> None:
    table, place_noise, query_path, truth_path = sys.argv[1:]
    generate.PLACE_NOISE = float(place_noise)
    factory = generate.VectorFactory(os.environ["REAL_VECTORS"], np.random.default_rng(generate.SEED + 1))
    queries = np.array(list(json.load(open(query_path, encoding="utf-8")).values()), dtype=np.float32)
    connection = await generate.connect(os.environ["LOAD_DATABASE_URL"])
    await connection.set_type_codec("halfvec", schema="public", format="binary", encoder=halfvec_encoder, decoder=bytes)
    await connection.execute(f"""CREATE UNLOGGED TABLE {table} (place_id BIGINT NOT NULL, slot SMALLINT NOT NULL, embedding HALFVEC(1024) NOT NULL);
        ALTER TABLE {table} ALTER COLUMN embedding SET STORAGE PLAIN""")
    best = np.full((len(queries), generate.PLACE_COUNT), -1, dtype=np.float32)
    probes, nearest = None, None
    for first in range(0, generate.PLACE_COUNT, generate.BATCH_PLACES):
        _, chunks = factory.make(generate.BATCH_PLACES)
        flat = chunks.reshape(-1, generate.DIMENSION)
        best[:, first:first + len(chunks)] = (queries @ flat.T).reshape(len(queries), len(chunks), -1).max(axis=2)
        if probes is None:
            probes, nearest = chunks[:40].reshape(-1, generate.DIMENSION), np.full(400, -1.0)
            flat = chunks[40:].reshape(-1, generate.DIMENSION)
        nearest = np.maximum(nearest, (probes @ flat.T).max(axis=1))
        await connection.copy_records_to_table(table, columns=("place_id", "slot", "embedding"), records=[
            (first + place + 1, slot + 1, chunks[place, slot]) for place in range(len(chunks)) for slot in range(generate.CHUNKS_PER_PLACE)])
    print("다른 장소 최근접 유사도 5/50/95%", np.percentile(nearest, (5, 50, 95)).round(3).tolist(), flush=True)
    truth = []
    for _, center, radius in measure.SCENARIOS:
        metadata = measure.PlaceMetadataFilter.build(measure.filters_for(center, radius))
        eligible = np.array([row[0] for row in await connection.fetch(
            "SELECT place_id FROM place_embeddings WHERE " + " AND ".join(metadata.conditions) + " ORDER BY place_id", *metadata.parameters)])
        order = np.argsort(-best[:, eligible - 1], axis=1, kind="stable")[:, :measure.TOP_K]
        truth.append([eligible[row].tolist() for row in order])
    json.dump(truth, open(truth_path, "w"))
    await connection.close()


if __name__ == "__main__":
    asyncio.run(main())
