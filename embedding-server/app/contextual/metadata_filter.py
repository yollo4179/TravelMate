"""Authoritative metadata eligibility, before query encoding and vector comparison."""
from __future__ import annotations
from dataclasses import dataclass
from typing import Any


@dataclass(frozen=True)
class PlaceMetadataFilter:
    conditions: tuple[str, ...]
    parameters: tuple[Any, ...]

    @classmethod
    def build(cls, filters: dict[str, Any], offset: int = 0) -> PlaceMetadataFilter:
        conditions = ["document_status = 'READY'", "source_version = latest_seen_version"]
        parameters: list[Any] = []
        district_codes = filters.get("legal_district_codes")
        if district_codes:
            parameters.append(district_codes)
            conditions.append(f"legal_district_code = ANY(${offset + len(parameters)}::text[])")
        # 이름은 행정구역이 바뀌면 어긋나므로 코드가 오면 쓰지 않는다. 코드 없이 부르는 평가 도구만 이름으로 거른다.
        for column in ("category",) if district_codes else ("region", "city", "category"):
            value = filters.get(column)
            if value and value.strip():
                parameters.append(value)
                conditions.append(f"{column} = ${offset + len(parameters)}")
        if filters.get("exclude_place_ids"):
            parameters.append(filters["exclude_place_ids"])
            excluded = f"ANY(${offset + len(parameters)}::bigint[])"
            # 창경궁을 빼면 창경궁 홍화문도 뺀다. 상위 장소가 없으면 NULL이라 비교가 거짓이 되도록 감싼다.
            conditions.append(f"NOT (place_id = {excluded} OR COALESCE(parent_place_id = {excluded}, false))")
        area = filters.get("area")
        if area:
            center = area["center"]
            parameters.extend([center["lon"], center["lat"], area["radius_meters"]])
            longitude, latitude, radius = range(offset + len(parameters) - 2, offset + len(parameters) + 1)
            # 좌표가 없는 장소는 location이 NULL이라 자동으로 빠진다. PostGIS 좌표는 경도, 위도 순서다.
            conditions.append(
                f"ST_DWithin(location, ST_SetSRID(ST_MakePoint(${longitude}, ${latitude}), 4326)::geography, ${radius})"
            )
        return cls(tuple(conditions), tuple(parameters))

    async def execute(self, pool: Any) -> list[int]:
        query = "SELECT place_id FROM place_embeddings WHERE " + " AND ".join(self.conditions)
        async with pool.acquire() as connection:
            return [row["place_id"] for row in await connection.fetch(query, *self.parameters)]
