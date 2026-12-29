"""두 검사 스크립트가 함께 쓰는 읽기 함수."""
from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any

import asyncpg

HERE = Path(__file__).resolve().parent
DATASETS = HERE.parents[2] / "datasets"
AFTER_DATABASE = "travel_search_after"
REVIEWED_SQL = """
    SELECT DISTINCT a.chunk_id::text AS chunk_id, a.place_id FROM place_active_chunks a
    JOIN retrieval_chunk_contexts c USING (chunk_id, context_version)
    WHERE c.document->'generation'->>'provider' = 'reviewed-excerpt'
"""


def read_jsonl(path: str) -> list[dict[str, Any]]:
    return [json.loads(line) for line in (DATASETS / path).read_text(encoding="utf-8").splitlines()]


def load_runs(directory: Path, mode: str) -> dict[str, dict[str, Any]]:
    configurations = json.loads((HERE / f"{mode}.json").read_text(encoding="utf-8"))["configurations"]
    return {entry["name"]: {**entry, **json.loads((directory / f"{entry['name']}.json").read_text(encoding="utf-8"))}
            for entry in configurations}


async def connect(database: str) -> asyncpg.Connection:
    return await asyncpg.connect(os.environ["DATABASE_URL_PREFIX"] + database)


async def reviewed_chunks() -> dict[str, int]:
    """후기 청크 번호 → 장소 번호."""
    connection = await connect(AFTER_DATABASE)
    try:
        return {row["chunk_id"]: row["place_id"] for row in await connection.fetch(REVIEWED_SQL)}
    finally:
        await connection.close()


def first_correct_rank(results: list[dict[str, Any]], answers: list[int]) -> int | None:
    return next((rank for rank, place in enumerate(results, 1) if place["place_id"] in answers), None)
