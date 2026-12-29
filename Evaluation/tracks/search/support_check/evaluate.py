"""라벨을 붙인 근거로 확인 방법을 비교한다.

사용법: python -m Evaluation.tracks.search.support_check.evaluate <자료 폴더> <tune|final> <비용 한도($)> <방법...>
자료 폴더에는 items.jsonl, labels.json, split.json이 있어야 한다. OPENAI_API_KEY는 환경 변수로 받는다.
final은 방법을 정한 뒤 한 번만 쓴다. 이미 쓴 자료 폴더에서는 다시 돌지 않는다.
"""
from __future__ import annotations

import json
import os
import statistics
import sys
from collections import defaultdict
from enum import StrEnum
from pathlib import Path
from typing import Any

from .checks import Evidence, Ledger, Method, OpenAiAnswers, Rating, RerankerScores, Timed, registry, select, timed

# LLM을 부르지 않는 방법은 몇 번을 돌려도 답이 같다.
REPEATS = {Method.RERANKER: 1, Method.NO_CHECK: 1, Method.SHORT_CONDITION: 3, Method.SECOND_JUDGMENT: 3}


class Part(StrEnum):
    TUNE = "tune"
    FINAL = "final"


def questions(source: Path, part: Part) -> dict[str, list[Evidence]]:
    split = json.loads((source / "split.json").read_text(encoding="utf-8"))
    rows = [json.loads(line) for line in (source / "items.jsonl").read_text(encoding="utf-8").splitlines()]
    grouped: dict[str, list[Evidence]] = defaultdict(list)
    # 탈락한 것과 통과한 것이 차례로 놓이면 앞 단계의 결과가 드러나므로 장소 번호순으로 섞는다.
    for row in sorted(rows, key=lambda row: (row["place_id"], row["condition"])):
        if split[row["question_id"]] == part:
            grouped[row["question_id"]].append(Evidence(row["id"], row["condition"], tuple(sentence["text"] for sentence in row["sentences"])))
    return dict(grouped)


def summary(runs: list[dict[str, Timed]], labels: dict[str, str]) -> dict[str, Any]:
    repeated = [{id: passed for run in question_runs.values() for id, passed in run.passed.items()} for question_runs in runs]
    ids = list(repeated[0])

    def passed(rating: Rating) -> dict[str, Any]:
        mine = [id for id in ids if labels[id] == rating]
        return {"count": len(mine), "passed": [sum(run[id] for id in mine) for run in repeated]}

    timings = [run for question_runs in runs for run in question_runs.values()]
    return {
        **{rating.name: passed(rating) for rating in Rating},
        "same_answer": sum(len({run[id] for run in repeated}) == 1 for id in ids) / len(ids),
        "seconds_mean": statistics.mean(run.seconds for run in timings),
        "seconds_max": max(run.seconds for run in timings),
        "cost_per_question": statistics.mean(run.cost for run in timings),
    }


def main() -> None:
    source, part, limit = Path(sys.argv[1]), Part(sys.argv[2]), float(sys.argv[3])
    methods = [Method(name) for name in sys.argv[4:]]
    out = source / f"{part}.json"
    if part == Part.FINAL and out.exists():
        raise SystemExit("확인용은 이미 썼습니다")
    labels = json.loads((source / "labels.json").read_text(encoding="utf-8"))
    answers = OpenAiAnswers(os.environ["OPENAI_API_KEY"], Ledger(source / "llm-cost.jsonl", limit))
    checks, grouped = registry(answers, RerankerScores()), questions(source, part)
    result: dict[str, Any] = {}
    for method in methods:
        check = select(checks, method)
        runs = [{question: timed(check, evidences, answers) for question, evidences in grouped.items()} for _ in range(REPEATS[method])]
        result[method] = {
            "summary": summary(runs, labels),
            "passed": [{id: passed for run in question_runs.values() for id, passed in run.passed.items()} for question_runs in runs],
        }
        print(method, json.dumps(result[method]["summary"], ensure_ascii=False))
    out.write_text(json.dumps(result, ensure_ascii=False), encoding="utf-8")
    print("지금까지 비용", round(answers.cost, 4))


if __name__ == "__main__":
    main()
