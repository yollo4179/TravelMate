"""비교 도구가 후보 차이를 잡고, 근거와 어긋난 추천을 정한 대로 세는지 확인한다."""
import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from review_compare import Label, require_same_candidates, summary, write  # noqa: E402

DESCRIPTION, REVIEW = "넓은 공원이다.", "바람이 시원했다."


def run(folder: Path, sentences: list[tuple[str, str]], confirmed: list[int]) -> Path:
    (folder / "app/observations").mkdir(parents=True)
    judged = {"message": "바람 쐴 곳", "searchQuery": "바람", "places": [
        {"placeId": 1, "name": "공원", "sentences": [{"id": number, "from": source, "text": text} for number, (source, text) in enumerate(sentences, 1)]}]}
    body = {"input": [{"content": json.dumps(judged, ensure_ascii=False)}], "text": {"format": {"name": "recommendation_judgment_v1"}}}
    write(folder / "llm-inputs.jsonl", [{"body": body}])
    write(folder / "app/observations/execution.jsonl", [{"event": "SUPPORT_CHECK", "jobId": "j", "payload": {
        "confirmed": [{"placeId": 1, "condition": "바람", "sentenceIds": confirmed}]}}])
    write(folder / "results.jsonl", [{"id": "Q1", "query": "바람 쐴 곳", "job": {"jobId": "j", "status": "SUCCEEDED", "result": {"items": [{"placeId": 1}]}}}])
    return folder


def test_added_reviews_are_the_same_candidates_but_another_description_is_not(tmp_path: Path) -> None:
    run(tmp_path / "off", [("장소 설명", DESCRIPTION)], [1])
    run(tmp_path / "on", [("장소 설명", DESCRIPTION), ("후기", REVIEW)], [1])
    require_same_candidates(tmp_path)
    run(tmp_path / "other/off", [("장소 설명", DESCRIPTION)], [1])
    run(tmp_path / "other/on", [("장소 설명", REVIEW)], [1])
    with pytest.raises(SystemExit):
        require_same_candidates(tmp_path / "other")


def test_a_recommendation_is_off_only_when_every_shown_sentence_is_wrong(tmp_path: Path) -> None:
    side = run(tmp_path / "on", [("장소 설명", DESCRIPTION), ("후기", REVIEW)], [1, 2])
    labels = {("Q1", "바람", 1, DESCRIPTION): Label.WRONG, ("Q1", "바람", 1, REVIEW): Label.WEAK}
    found = summary(side, {"Q1"}, labels)
    assert (found["근거"], found["틀림"], found["약함"], found["어긋난 추천"], found["0곳"]) == (2, 1, 1, 0, 0)
    assert summary(side, {"Q1"}, dict.fromkeys(labels, Label.WRONG))["어긋난 추천"] == 1
