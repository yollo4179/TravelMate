"""NLI 모델이 근거 문장에서 조건을 이끌어 낼 수 있다고 보는지 잰다. torch가 있는 임베딩 이미지 안에서 돌린다.

사용법: python -m Evaluation.tracks.search.support_check.nli <모델 폴더> <자료 폴더> <tune|final> <결과 폴더>
tune은 기준값을 고르고, final은 고른 기준값으로 한 번만 잰다.
"""
from __future__ import annotations

import json
import statistics
import sys
import time
from collections import Counter
from collections.abc import Callable, Sequence
from pathlib import Path

from .checks import Evidence, Rating
from .evaluate import Part, questions
from .hypothesis import hypothesis

MAX_TOKENS = 512
MIN_CORRECT = 0.80
MAX_WRONG = 0.05

Entails = Callable[[list[tuple[str, str]]], list[float]]


def evidence_scores(evidences: Sequence[Evidence], entails: Entails) -> dict[str, float]:
    """문장마다 따로 재고, 가장 높은 함의 확률을 그 근거의 점수로 쓴다. 한 질문의 짝은 한꺼번에 넣는다."""
    pairs = list(dict.fromkeys((text, hypothesis(each.condition)) for each in evidences for text in each.sentences))
    probabilities = dict(zip(pairs, entails(pairs), strict=True))
    return {each.id: max(probabilities[text, hypothesis(each.condition)] for text in each.sentences) for each in evidences}


def counts(scores: dict[str, float], labels: dict[str, str], threshold: float) -> dict[str, int]:
    passed = Counter(labels[id] for id, score in scores.items() if score >= threshold)
    return {rating.name: passed[rating] for rating in Rating}


def choose_threshold(scores: dict[str, float], labels: dict[str, str]) -> tuple[float, bool]:
    """(기준값, 두 조건을 만족하는 값이 있었는지). 만족하는 값이 없으면 틀림 비율만 지키는 값 가운데 맞음 비율이 가장 높은 것."""
    rows = []
    for threshold in sorted(set(scores.values())):
        passed = counts(scores, labels, threshold)
        total = sum(passed.values())
        rows.append((threshold, passed["CORRECT"], passed["CORRECT"] / total, passed["WRONG"] / total))
    allowed = [row for row in rows if row[3] <= MAX_WRONG]
    qualified = [row for row in allowed if row[2] >= MIN_CORRECT]
    if qualified:
        return max(qualified, key=lambda row: (row[1], row[0]))[0], True
    return max(allowed, key=lambda row: (row[2], row[1], row[0]))[0], False


def load(model_path: Path) -> Entails:
    import torch
    from transformers import AutoModelForSequenceClassification, AutoTokenizer

    tokenizer = AutoTokenizer.from_pretrained(model_path)
    # 모델 카드에 fp16을 지원하지 않는다고 적혀 있다.
    model = AutoModelForSequenceClassification.from_pretrained(model_path, dtype=torch.float32).to("cuda").eval()
    entailment = model.config.label2id["entailment"]

    @torch.inference_mode()
    def entails(pairs: list[tuple[str, str]]) -> list[float]:
        inputs = tokenizer([premise for premise, _ in pairs], [claim for _, claim in pairs],
                           padding=True, truncation="only_first", max_length=MAX_TOKENS, return_tensors="pt").to("cuda")
        return torch.softmax(model(**inputs).logits.float(), -1)[:, entailment].tolist()

    entails([("준비", "준비")])
    print("GPU 메모리 MB: 모델", round(torch.cuda.memory_allocated() / 2**20), "종류", next(model.parameters()).dtype)
    return entails


def main() -> None:
    model_path, source, part, out = Path(sys.argv[1]), Path(sys.argv[2]), Part(sys.argv[3]), Path(sys.argv[4])
    result_path = out / f"nli-{part}.json"
    if part == Part.FINAL and result_path.exists():
        raise SystemExit("마지막 시험은 이미 썼습니다")
    labels = json.loads((source / "labels.json").read_text(encoding="utf-8"))
    entails = load(model_path)
    import torch

    scores: dict[str, float] = {}
    seconds, sizes = [], []
    for evidences in questions(source, part).values():
        started = time.perf_counter()
        scores |= evidence_scores(evidences, entails)
        seconds.append(time.perf_counter() - started)
        sizes.append(sum(len(each.sentences) for each in evidences))
    if part == Part.TUNE:
        threshold, qualified = choose_threshold(scores, labels)
    else:
        tuned = json.loads((out / "nli-tune.json").read_text(encoding="utf-8"))
        threshold, qualified = tuned["threshold"], tuned["qualified"]
    passed = counts(scores, labels, threshold)
    result = {
        "threshold": threshold, "qualified": qualified, "passed": passed,
        "count": {rating.name: sum(labels[id] == rating for id in scores) for rating in Rating},
        "seconds_median": statistics.median(seconds), "seconds_p95": statistics.quantiles(seconds, n=20)[-1], "seconds_max": max(seconds),
        "sentences_median": statistics.median(sizes), "sentences_max": max(sizes),
        "gpu_peak_mb": round(torch.cuda.max_memory_reserved() / 2**20),
    }
    print(json.dumps(result, ensure_ascii=False))
    result_path.write_text(json.dumps({**result, "scores": scores}, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    main()
