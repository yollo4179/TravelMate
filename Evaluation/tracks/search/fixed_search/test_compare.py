import json
from pathlib import Path

import pytest

from Evaluation.tracks.search.fixed_search.compare import compare, recommended


def test_counts_bands_and_names_places_that_changed() -> None:
    lines = compare({"A1": {1: "가", 2: "나"}, "A2": {}}, {"A1": {1: "가", 2: "나", 3: "다"}, "A2": {}})
    assert lines == [
        "앞 3곳 0, 1~2곳 1, 0곳 1",
        "뒤 3곳 1, 1~2곳 0, 0곳 1",
        "질문 2개 중 추천이 달라진 질문 1개, 구간이 달라진 질문 1개",
        "A1: 빠짐 [], 들어옴 ['다']",
    ]


def test_different_questions_or_failed_jobs_are_not_compared(tmp_path: Path) -> None:
    with pytest.raises(ValueError):
        compare({"A1": {}}, {"A2": {}})
    failed = tmp_path / "results.jsonl"
    failed.write_text(json.dumps({"id": "A1", "job": {"status": "FAILED", "result": None}}), encoding="utf-8")
    with pytest.raises(ValueError):
        recommended(failed)
