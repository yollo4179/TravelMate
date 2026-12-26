"""ReviewComparisonRunTest가 남긴 결과를 LLM 없이 검사한다. 거리는 검색 코드와 따로 PostGIS로 다시 잰다.

사용법: python check_final.py <결과 폴더>. 같은 폴더에 checks.json을 쓴다.
"""
from __future__ import annotations

import asyncio
import json
import math
from pathlib import Path
import statistics
import sys
from typing import Any

import asyncpg

from common_reader import connect, first_correct_rank, load_runs, read_jsonl, reviewed_chunks

DETOUR_FACTOR, METERS_PER_MINUTE = 1.3, 67
BASELINE = "before"
TOP = 3
CIRCLE_SQL = """
    SELECT p.place_id, p.name, ST_Distance(p.location, ST_SetSRID(ST_MakePoint($1, $2), 4326)::geography) AS meters
    FROM place_embeddings p WHERE p.document_status = 'READY' AND p.location IS NOT NULL
"""


def walk_minutes(meters: float) -> int:
    return math.ceil(meters * DETOUR_FACTOR / METERS_PER_MINUTE)


def center_of(question: dict[str, Any]) -> tuple[float, float] | None:
    """검색 결과가 아니라 질문 파일에 고정한 기준점을 쓴다."""
    expected = question["expected"]
    point = question["request"]["current_location"] if expected.get("type") == "CURRENT_LOCATION" else expected.get("anchor")
    return (point["lon"], point["lat"]) if point and "lat" in point else None


def interpretation_errors(question: dict[str, Any], output: dict[str, Any], names: dict[int, str]) -> list[str]:
    expected, applied = question["expected"], output["applied_location"] or {}
    if expected["status"] != "OK":
        return [] if output["status"] == expected["status"] else [f"status={output['status']}"]
    anchor = expected["anchor"] or {}
    checks = {
        "type": (applied.get("type"), expected["type"]),
        "label": (applied.get("label"), names.get(anchor.get("place_id")) or anchor.get("city") or "현재 위치"),
        "radius": (applied.get("radiusMeters"), expected["radius_meters"]),
        "walk": (applied.get("walkMinutes"), expected["walk_minutes"]),
    }
    return [f"{name}={actual}" for name, (actual, wanted) in checks.items() if actual != wanted] + (
        [] if output["status"] in ("OK", "NO_RESULTS") else [f"status={output['status']}"])


async def allowed_places(connection: asyncpg.Connection, question: dict[str, Any]) -> dict[int, str]:
    """기대하는 범위 안에 있고 빼야 할 장소가 아닌 장소."""
    expected = question["expected"]
    if expected["type"] == "ADMIN_AREA":
        rows = await connection.fetch(
            "SELECT place_id, name FROM place_embeddings WHERE document_status = 'READY' AND city = $1",
            expected["anchor"]["city"],
        )
        return {row["place_id"]: row["name"] for row in rows}
    banned = [place["place_id"] for place in [expected["anchor"], *expected["exclude"]] if place]
    children = await connection.fetch(
        "SELECT place_id FROM place_embeddings WHERE parent_place_id = ANY($1::bigint[])", banned)
    blocked = {*banned, *(row["place_id"] for row in children)}
    rows = await connection.fetch(CIRCLE_SQL, *center_of(question))
    limit = expected["walk_minutes"]
    return {
        row["place_id"]: row["name"] for row in rows
        if row["place_id"] not in blocked and row["meters"] <= expected["radius_meters"]
        and (limit is None or walk_minutes(row["meters"]) <= limit)
    }


async def check_location(connection: asyncpg.Connection, outputs: dict[str, Any]) -> list[dict[str, Any]]:
    checked = []
    # 질문의 이름과 DB 이름은 다를 수 있어("동대문디자인플라자"와 "동대문디자인플라자(DDP)") 장소 번호로 맞는지 본다.
    names = {row["place_id"]: row["name"] for row in await connection.fetch("SELECT place_id, name FROM place_embeddings")}
    for question in read_jsonl("location-v1.0.0/questions.jsonl"):
        output = outputs[question["id"]]
        allowed = await allowed_places(connection, question) if question["expected"]["status"] == "OK" else {}
        returned = output["results"]
        checked.append({
            "id": question["id"],
            "status": output["status"],
            "interpretation_errors": interpretation_errors(question, output, names),
            "places_in_range": len(allowed),
            "reported_in_range": output["candidate_count"],
            "returned": [f"{place['place_id']} {place['name']}" for place in returned],
            "distances": [place["distance_meters"] for place in returned],
            "violations": [place["place_id"] for place in returned if place["place_id"] not in allowed],
            "missing": max(0, min(3, len(allowed)) - len(returned)) if question["expected"]["status"] == "OK" else 0,
            "suggested_expansion": output["suggested_expansion"],
        })
    return checked


def regression_report(run: dict[str, Any], golden: dict[str, dict[str, Any]]) -> dict[str, Any]:
    ranks = {row["id"]: first_correct_rank(row["results"], golden[row["id"]]["relevant_place_ids"]) for row in run["regression"]}
    return {
        "queries": len(ranks),
        "first_correct": sum(rank == 1 for rank in ranks.values()),
        "answer_among_candidates": sum(rank is not None for rank in ranks.values()),
        "relevant_places_among_candidates": sum(
            place["place_id"] in golden[row["id"]]["relevant_place_ids"] for row in run["regression"] for place in row["results"]),
    }


def rerank_milliseconds(directory: Path) -> dict[str, dict[str, float]]:
    rows = [json.loads(line) for line in (directory / "rerank-times.jsonl").read_text(encoding="utf-8").splitlines()]
    report = {}
    for name in dict.fromkeys(row["configuration"] for row in rows):
        times = [row["milliseconds"] for row in rows if row["configuration"] == name]
        places = [row["places"] for row in rows if row["configuration"] == name]
        if len(times) > 1:
            report[name] = {"requests": len(times), "median": round(statistics.median(times), 1),
                            "p95": round(statistics.quantiles(times, n=20, method="inclusive")[-1], 1),
                            "median_places": statistics.median(places), "max_places": max(places)}
    return report


def dropped_candidates(baseline: dict[str, Any], run: dict[str, Any]) -> dict[str, int]:
    """적용 전 후보였는데 이 방식의 후보에는 없는 장소 수."""
    return {part: sum(len({place["place_id"] for place in old["results"]} - {place["place_id"] for place in new["results"]})
                      for old, new in zip(baseline[part], run[part], strict=True)) for part in ("experience", "regression")}


def linked_top_places(run: dict[str, Any], parents: dict[int, int]) -> dict[str, list[str]]:
    """상위 3곳에 상위·하위로 연결된 장소나 상위 장소가 같은 장소가 함께 나온 질문."""
    def overlaps(places: list[dict[str, Any]]) -> bool:
        families = [parents.get(place["place_id"], place["place_id"]) for place in places[:TOP]]
        return len(set(families)) < len(families)
    return {part: [row["id"] for row in run[part] if overlaps(row["results"])] for part in ("experience", "location", "regression")}


def first_changes(baseline: dict[str, Any], run: dict[str, Any], golden: dict[str, dict[str, Any]]) -> list[dict[str, Any]]:
    changes = []
    for old, new in zip(baseline["regression"], run["regression"], strict=True):
        first, now = old["results"][0], new["results"][0]
        if first["place_id"] == now["place_id"]:
            continue
        relevant = golden[old["id"]]["relevant_place_ids"]
        changes.append({
            "id": old["id"], "query": golden[old["id"]]["query"], "before": first["name"], "now": now["name"],
            "before_correct": first["place_id"] in relevant, "now_correct": now["place_id"] in relevant,
        })
    return changes


def reviewed_share(rows: list[dict[str, Any]], reviewed: set[int], count: int) -> dict[str, int]:
    places = [place["place_id"] for row in rows for place in row["results"][:count]]
    return {"places": len(places), "reviewed": sum(place_id in reviewed for place_id in places)}


async def main(directory: Path) -> None:
    runs = load_runs(directory, "final")
    golden = {row["case_id"]: row for row in read_jsonl("v1.3.0/golden.jsonl")}
    chunks = await reviewed_chunks()
    reviewed = set(chunks.values())
    report: dict[str, Any] = {"reviewed_places": len(reviewed)}
    for name, run in runs.items():
        connection = await connect(run["database"])
        location = await check_location(connection, {row["id"]: row for row in run["location"]})
        parents = {row["place_id"]: row["parent_place_id"] for row in await connection.fetch(
            "SELECT place_id, parent_place_id FROM place_embeddings WHERE parent_place_id IS NOT NULL")}
        await connection.close()
        report[name] = {
            "interpretation_correct": sum(not row["interpretation_errors"] for row in location),
            "returned_places": sum(len(row["returned"]) for row in location),
            "range_violations": sum(len(row["violations"]) for row in location),
            "missing_results": sum(row["missing"] for row in location),
            "attached_reviews": {part: sum(evidence["chunk_id"] in chunks for row in run[part] for place in row["results"]
                                           for evidence in place["evidence"]) for part in ("experience", "regression")},
            "experience_top3": reviewed_share(run["experience"], reviewed, TOP),
            "candidates": {part: reviewed_share(run[part], reviewed, None) for part in ("experience", "regression")},
            "linked_places_in_top3": linked_top_places(run, parents),
            "dropped_baseline_candidates": dropped_candidates(runs[BASELINE], run),
            "regression": regression_report(run, golden),
            "regression_first_changes": first_changes(runs[BASELINE], run, golden),
            "location": location,
        }
    pooled = {part: {key: sorted({place["place_id"] for run in runs.values() for row in run[part] if row["id"] == key
                                  for place in row["results"][:TOP]})
                     for key in [row["id"] for row in runs[BASELINE][part]]} for part in ("experience", "location")}
    report["pooled_top3"] = pooled
    report["rerank_milliseconds"] = rerank_milliseconds(directory)
    (directory / "checks.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({**report, "pooled_top3": {part: sum(map(len, rows.values())) for part, rows in pooled.items()}}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    asyncio.run(main(Path(sys.argv[1])))
