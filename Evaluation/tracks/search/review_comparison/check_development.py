"""개발용 질문 결과로 후기를 붙일 기준을 고를 자료를 만든다. 사용법: python check_development.py <결과 폴더>"""
from __future__ import annotations

import asyncio
import json
from pathlib import Path
import statistics
import sys

from common_reader import first_correct_rank, load_runs, read_jsonl, reviewed_chunks


async def main(directory: Path) -> None:
    runs = load_runs(directory, "development")
    chunks = await reviewed_chunks()
    questions = {row["id"]: row for row in read_jsonl("search-development-v1.0.0/questions.jsonl")}
    facts = [key for key, row in questions.items() if row["kind"] == "fact"]
    report = {}
    for name, run in runs.items():
        attached = [evidence["similarity"] for row in run["development"] for place in row["results"]
                    for evidence in place["evidence"] if evidence["chunk_id"] in chunks]
        results = {row["id"]: row["results"] for row in run["development"]}
        ranks = {key: first_correct_rank(results[key], questions[key]["answer_place_ids"]) for key in facts}
        report[name] = {
            "attached_reviews": len(attached),
            "similarity_quartiles": [round(value, 4) for value in statistics.quantiles(attached, n=4)] if attached else None,
            "fact_first_correct": sum(rank == 1 for rank in ranks.values()),
            "fact_answer_ranks": ranks,
            "experience_top3": {key: [f"{place['place_id']} {place['name']}" for place in results[key][:3]] for key in questions if key not in facts},
        }
    (directory / "checks.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    asyncio.run(main(Path(sys.argv[1])))
