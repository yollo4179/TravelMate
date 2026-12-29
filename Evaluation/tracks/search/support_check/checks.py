"""LLM이 충족이라고 고른 근거를 한 번 더 확인하는 방법들. 앱에는 연결하지 않은 시험 코드다."""
from __future__ import annotations

import json
import time
import urllib.request
from collections.abc import Sequence
from dataclasses import dataclass, field
from enum import StrEnum
from pathlib import Path
from typing import Any, Protocol

RERANK_URL = "http://127.0.0.1:8000/rerank"
OPENAI_URL = "https://api.openai.com/v1/responses"
MODEL = "gpt-5.4-mini-2026-03-17"
INPUT_PRICE = 0.75e-6
OUTPUT_PRICE = 4.5e-6
MIN_SUPPORT_SCORE = 0.01
PROMPTS = Path(__file__).parent / "prompts"


class Method(StrEnum):
    RERANKER = "A"
    NO_CHECK = "B"
    SHORT_CONDITION = "C"
    SECOND_JUDGMENT = "D"


class Rating(StrEnum):
    CORRECT = "맞음"
    WEAK = "약함"
    WRONG = "틀림"


@dataclass(frozen=True)
class Evidence:
    """한 장소의 한 조건과, 앞 단계가 고른 근거 문장."""

    id: str
    condition: str
    sentences: tuple[str, ...]


@dataclass
class Ledger:
    """실행을 여러 번 나눠도 비용을 이어서 세고, 한도를 넘으면 더 보내지 않는다."""

    path: Path
    limit: float
    total: float = field(init=False)

    def __post_init__(self) -> None:
        rows = self.path.read_text(encoding="utf-8").splitlines() if self.path.exists() else []
        self.total = sum(json.loads(row)["cost"] for row in rows)

    def require_budget(self) -> None:
        if self.total >= self.limit:
            raise RuntimeError(f"비용 한도 {self.limit}달러에 닿았습니다")

    def record(self, name: str, usage: dict[str, Any]) -> float:
        cost = usage["input_tokens"] * INPUT_PRICE + usage["output_tokens"] * OUTPUT_PRICE
        self.total += cost
        with self.path.open("a", encoding="utf-8", newline="\n") as file:
            file.write(json.dumps({"name": name, "input": usage["input_tokens"], "output": usage["output_tokens"], "cost": cost}) + "\n")
        return cost


class Answers(Protocol):
    cost: float

    def execute(self, name: str, user: dict[str, Any], schema: dict[str, Any]) -> dict[str, Any]: ...


class OpenAiAnswers:
    """앱의 판정 호출과 같은 모델, 생각 없음, temperature 0으로 부른다. cost는 지금까지 쓴 돈이다."""

    def __init__(self, api_key: str, ledger: Ledger) -> None:
        self.api_key = api_key
        self.ledger = ledger

    @property
    def cost(self) -> float:
        return self.ledger.total

    def execute(self, name: str, user: dict[str, Any], schema: dict[str, Any]) -> dict[str, Any]:
        self.ledger.require_budget()
        answer = post(OPENAI_URL, {
            "model": MODEL,
            "input": [
                {"role": "system", "content": (PROMPTS / f"{name}.txt").read_text(encoding="utf-8")},
                {"role": "user", "content": json.dumps(user, ensure_ascii=False)},
            ],
            "store": False,
            "max_output_tokens": 4096,
            "reasoning": {"effort": "none"},
            "temperature": 0.0,
            "text": {"format": {"type": "json_schema", "name": name, "strict": True, "schema": schema}},
        }, {"Authorization": f"Bearer {self.api_key}"})
        self.ledger.record(name, answer["usage"])
        return json.loads("".join(part["text"] for item in answer["output"] for part in item.get("content") or []))


class Scores(Protocol):
    def execute(self, query: str, texts: list[str]) -> list[float]: ...


class RerankerScores:
    def execute(self, query: str, texts: list[str]) -> list[float]:
        return post(RERANK_URL, {"query": query, "texts": texts}, {})["scores"]


def post(url: str, body: dict[str, Any], headers: dict[str, str]) -> dict[str, Any]:
    request = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json", **headers})
    with urllib.request.urlopen(request, timeout=120) as response:
        return json.load(response)


def object_schema(properties: dict[str, Any]) -> dict[str, Any]:
    return {"type": "object", "properties": properties, "required": list(properties), "additionalProperties": False}


def conditions_of(evidences: Sequence[Evidence]) -> list[str]:
    return list(dict.fromkeys(evidence.condition for evidence in evidences))


class Check(Protocol):
    def is_applicable(self, method: Method) -> bool: ...

    def execute(self, evidences: Sequence[Evidence]) -> dict[str, bool]:
        """한 질문의 근거를 모두 받아, 근거마다 통과했는지 돌려준다."""
        ...


class NoCheck:
    def is_applicable(self, method: Method) -> bool:
        return method == Method.NO_CHECK

    def execute(self, evidences: Sequence[Evidence]) -> dict[str, bool]:
        return {evidence.id: True for evidence in evidences}


class RerankerCheck:
    """앱의 SupportCheck와 같다: 조건마다 문장을 한 번에 넣고, 기준을 넘는 문장이 하나라도 있으면 통과한다."""

    def __init__(self, scores: Scores) -> None:
        self.scores = scores

    def is_applicable(self, method: Method) -> bool:
        return method == Method.RERANKER

    def execute(self, evidences: Sequence[Evidence]) -> dict[str, bool]:
        return self.passed(evidences, {condition: condition for condition in conditions_of(evidences)})

    def passed(self, evidences: Sequence[Evidence], queries: dict[str, str]) -> dict[str, bool]:
        related: dict[str, set[str]] = {}
        for condition, query in queries.items():
            texts = list(dict.fromkeys(text for evidence in evidences if evidence.condition == condition for text in evidence.sentences))
            related[condition] = {text for text, score in zip(texts, self.scores.execute(query, texts), strict=True) if score >= MIN_SUPPORT_SCORE}
        return {evidence.id: not related[evidence.condition].isdisjoint(evidence.sentences) for evidence in evidences}


class ShortConditionCheck:
    def __init__(self, answers: Answers, reranker: RerankerCheck) -> None:
        self.answers = answers
        self.reranker = reranker

    def is_applicable(self, method: Method) -> bool:
        return method == Method.SHORT_CONDITION

    def execute(self, evidences: Sequence[Evidence]) -> dict[str, bool]:
        conditions = conditions_of(evidences)
        cores = self.answers.execute(
            "short_condition",
            {"conditions": conditions},
            object_schema({"cores": {"type": "array", "minItems": len(conditions), "maxItems": len(conditions), "items": {"type": "string"}}}),
        )["cores"]
        return self.reranker.passed(evidences, dict(zip(conditions, cores, strict=True)))


class SecondJudgmentCheck:
    def __init__(self, answers: Answers) -> None:
        self.answers = answers

    def is_applicable(self, method: Method) -> bool:
        return method == Method.SECOND_JUDGMENT

    def execute(self, evidences: Sequence[Evidence]) -> dict[str, bool]:
        return {id: rating == Rating.CORRECT for id, rating in self.ratings(evidences).items()}

    def ratings(self, evidences: Sequence[Evidence]) -> dict[str, Rating]:
        numbered = list(enumerate(evidences, 1))
        answered = self.answers.execute(
            "second_judgment",
            {"conditions": [
                {"condition": condition, "items": [
                    {"number": number, "sentences": evidence.sentences} for number, evidence in numbered if evidence.condition == condition
                ]} for condition in conditions_of(evidences)
            ]},
            object_schema({"items": {"type": "array", "items": object_schema({
                "number": {"type": "integer"},
                "missing": {"type": "string"},
                "rating": {"type": "string", "enum": [rating.value for rating in Rating]},
            })}}),
        )["items"]
        given = {number: [Rating(item["rating"]) for item in answered if item["number"] == number] for number, _ in numbered}
        # 빠뜨리거나 두 번 답한 번호는 확인된 것이 아니다.
        return {evidence.id: given[number][0] if len(given[number]) == 1 else Rating.WEAK for number, evidence in numbered}


def registry(answers: Answers, scores: Scores) -> list[Check]:
    reranker = RerankerCheck(scores)
    return [reranker, NoCheck(), ShortConditionCheck(answers, reranker), SecondJudgmentCheck(answers)]


def select(checks: Sequence[Check], method: Method) -> Check:
    applicable = [check for check in checks if check.is_applicable(method)]
    if len(applicable) != 1:
        raise ValueError(f"확인 방법은 하나만 골라야 합니다: {method}")
    return applicable[0]


@dataclass(frozen=True)
class Timed:
    passed: dict[str, bool]
    seconds: float
    cost: float


def timed(check: Check, evidences: Sequence[Evidence], answers: Answers) -> Timed:
    started, before = time.perf_counter(), answers.cost
    passed = check.execute(evidences)
    return Timed(passed, time.perf_counter() - started, answers.cost - before)
