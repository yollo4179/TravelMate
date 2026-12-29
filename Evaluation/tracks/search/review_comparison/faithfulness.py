"""추천 이유의 Ragas Faithfulness를 잰다. 규칙은 대사 전체면 FAITHFULNESS.md, 사실 문장만이면 RECOMMENDATION_SCORING.md에 있다.

사용법: python faithfulness.py --reasons <reasons.jsonl 또는 inputs.jsonl> --output <새 폴더> --spent-usd <이미 쓴 돈> [--estimate]
환경 변수: OPENAI_API_KEY. 출력에는 후기 인용이 있어 커밋하지 않는 폴더를 준다.
"""
from __future__ import annotations

import argparse
import asyncio
from importlib.metadata import version
import json
import os
from pathlib import Path
import statistics
import sys
from typing import Any

from openai.lib._pydantic import to_strict_json_schema
from pydantic import BaseModel
from ragas.llms.base import InstructorBaseRagasLLM
from ragas.metrics.collections import Faithfulness
from ragas.metrics.collections.faithfulness.util import NLIStatementOutput, StatementGeneratorOutput
import tiktoken

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE.parents[2])]
from common.dataset.io import canonical_digest, digest  # noqa: E402
from common.execution.control import ExecutionBlocked, ExecutionSettings, Operation, RunControl, RunMode  # noqa: E402
from common.execution.judge_transport import bounded_completion, judge_client  # noqa: E402

MODEL = "gpt-5.4-2026-03-05"
INPUT_USD, OUTPUT_USD = 2.50e-6, 15e-6
MAX_OUTPUT_TOKENS = 4000
MAX_CALLS = 90
SOURCE_LABELS = {"tourapi": "TourAPI 설명", "web_excerpt": "웹 후기"}


def contexts(entry: dict[str, Any]) -> list[str]:
    """추천 이유를 만들 때 LLM에 넣은 장소 자료."""
    data = entry["input"]["serverEvidence"]["data"]
    applied = data.get("appliedLocation")
    texts = []
    for place in data["candidates"]:
        lines = [f"장소: {place['name']}"]
        for evidence in place["selectedEvidence"]:
            original = evidence["original"]
            lines.append(f"[{SOURCE_LABELS[original['source_type']]}] {original.get('title', '')} / "
                         f"{evidence['generatedSupplement'].get('context_text', '')}\n{original['chunk_text']}")
        if applied and place.get("distanceMeters") is not None:
            lines.append(f"{applied['label']}에서 {place['name']}까지 거리 {place['distanceMeters']}m, 추정 도보 {place['estimatedWalkMinutes']}분")
        texts.append("\n".join(lines))
    if applied:
        texts.append("적용한 위치 조건: " + json.dumps(applied, ensure_ascii=False))
    regions = [" ".join(filter(None, (row["region"], row["city"]))) for row in entry["input"]["executionFacts"]["returnedLocations"]]
    return [*texts, "추천한 장소들의 지역: " + ", ".join(regions)]


class WholeDialogue:
    """판정 후 설명 이전의 답. 사실과 대화가 한 대사에 섞여 있다."""
    rules, target, budget_usd = "FAITHFULNESS.md", 0.9, 2.00

    @staticmethod
    def is_applicable(entry: dict[str, Any]) -> bool:
        return "answer" in entry

    @staticmethod
    def text(entry: dict[str, Any]) -> str:
        return " ".join(cut["text"] for cut in entry["answer"]["dialogue"])

    @staticmethod
    def question(entry: dict[str, Any]) -> str:
        return entry["input"]["message"]

    contexts = staticmethod(contexts)


class FactSentences:
    """판정 후 설명의 답에서 LLM이 쓴 이유와 주의 문장만."""
    rules, target, budget_usd = "RECOMMENDATION_SCORING.md", 0.95, 3.00
    KINDS = ("REASON", "CAUTION")
    # RecommendationExplainer가 원문을 그대로 붙여 쓰는 문장의 앞부분.
    WRITTEN_BY_CODE = ("장소 설명에 이렇게 나와 있어요: “", "후기에 이렇게 나와 있어요: “", "이 조건은 이야기가 엇갈려요: ")

    @staticmethod
    def is_applicable(entry: dict[str, Any]) -> bool:
        return "placeNotes" in entry

    @classmethod
    def text(cls, entry: dict[str, Any]) -> str:
        names = {place["placeId"]: place["name"] for place in entry["evidence"]}
        return "\n".join(f"{names[note['placeId']]}: {line['text']}" for note in entry["placeNotes"] for line in note["lines"]
                         if line["kind"] in cls.KINDS and not line["text"].startswith(cls.WRITTEN_BY_CODE))

    @staticmethod
    def question(entry: dict[str, Any]) -> str:
        return entry["message"]

    @staticmethod
    def contexts(entry: dict[str, Any]) -> list[str]:
        """설명 단계에 실제로 넣은 문장만. 판정 단계에서 떨어진 문장은 LLM이 보지 못했다."""
        texts = []
        for place in (entry["explanationInput"] or {}).get("places", []):
            given = [*place["reasons"], *(sentence for caution in place["cautions"] for side in ("supports", "opposes") for sentence in caution[side])]
            sentences = {sentence["id"]: f"[{sentence['from']}] {sentence['text']}" for sentence in given}
            texts.append("\n".join([f"장소: {place['name']}", *sentences.values()]))
        return texts


FORMATS = (WholeDialogue, FactSentences)


def format_of(entries: list[dict[str, Any]]) -> type[WholeDialogue] | type[FactSentences]:
    applicable = [answer_format for answer_format in FORMATS if all(answer_format.is_applicable(entry) for entry in entries)]
    if len(applicable) != 1:
        raise ValueError("답의 형식을 하나로 정할 수 없습니다")
    return applicable[0]


class BudgetedRagasLlm(InstructorBaseRagasLLM):
    """Ragas의 호출을 공통 실행 경로로 보내 호출 수, 비용, 요청과 응답을 남긴다."""

    def __init__(self, control: RunControl, client: Any, spent_usd: float, budget_usd: float) -> None:
        self.control = control
        self.client = client
        self.spent_usd = spent_usd
        self.budget_usd = budget_usd
        self.case_id = ""
        self.retries = 0
        self.outputs: list[BaseModel] = []
        self.tokens = tiktoken.get_encoding("o200k_base")

    def generate(self, prompt: str, response_model: type[BaseModel]) -> BaseModel:
        raise NotImplementedError("비동기로만 부릅니다")

    async def agenerate(self, prompt: str, response_model: type[BaseModel]) -> BaseModel:
        schema = {"name": response_model.__name__, "strict": True, "schema": to_strict_json_schema(response_model)}
        request = {
            "model": MODEL, "messages": [{"role": "user", "content": prompt}], "temperature": 0, "reasoning_effort": "none",
            "max_completion_tokens": MAX_OUTPUT_TOKENS, "store": False, "response_format": {"type": "json_schema", "json_schema": schema},
        }
        reserve = (len(self.tokens.encode(prompt)) * 1.2 + 1000) * INPUT_USD + MAX_OUTPUT_TOKENS * OUTPUT_USD
        for last_attempt in (False, True):
            if self.spent_usd + reserve > self.budget_usd:
                raise ExecutionBlocked(f"상한 ${self.budget_usd}을 넘을 수 있어 멈춥니다. 지금까지 ${self.spent_usd:.4f}")
            completion = await bounded_completion(self.control, self.case_id, request, client=self.client)
            self.spent_usd += completion["usage"]["prompt_tokens"] * INPUT_USD + completion["usage"]["completion_tokens"] * OUTPUT_USD
            try:
                return self._checked(completion, response_model)
            except ValueError as exception:
                if last_attempt:
                    raise
                self.retries += 1
                print("다시 부름", self.case_id, exception, flush=True)
        raise AssertionError("도달할 수 없습니다")

    def _checked(self, completion: dict[str, Any], response_model: type[BaseModel]) -> BaseModel:
        choice = completion["choices"][0]
        if choice["finish_reason"] != "stop" or not choice["message"].get("content"):
            raise ValueError("채점 응답이 끝까지 오지 않았습니다")
        output = response_model.model_validate_json(choice["message"]["content"])
        if isinstance(output, NLIStatementOutput) and len(output.statements) != len(self.outputs[-1].statements):
            raise ValueError("나눈 주장 수와 판정 수가 다릅니다")
        self.outputs.append(output)
        return output


async def score(llm: BudgetedRagasLlm, entry: dict[str, Any]) -> dict[str, Any]:
    llm.case_id = entry["id"]
    llm.outputs = []
    answer_format = format_of([entry])
    response = answer_format.text(entry)
    result = await Faithfulness(llm=llm).ascore(
        user_input=answer_format.question(entry),
        response=response,
        retrieved_contexts=answer_format.contexts(entry),
    )
    verdicts = llm.outputs[-1].statements if isinstance(llm.outputs[-1], NLIStatementOutput) else []
    return {"id": entry["id"], "score": result.value, "response": response, "rejected_by_app": entry.get("rejected_by_app"),
            "statements": [verdict.model_dump() for verdict in verdicts]}


def estimate_usd(entries: list[dict[str, Any]]) -> float:
    """주장으로 나누기(입력 약 1,000토큰)와 판정하기(근거 + 약 1,400토큰). 출력은 합쳐 약 900토큰으로 본다."""
    tokens = tiktoken.get_encoding("o200k_base")
    prompts = sum(len(tokens.encode("\n".join(format_of([entry]).contexts(entry)))) + 2400 for entry in entries)
    return prompts * INPUT_USD + len(entries) * 900 * OUTPUT_USD


async def main(arguments: argparse.Namespace) -> None:
    entries = [json.loads(line) for line in arguments.reasons.read_text(encoding="utf-8").splitlines()]
    answer_format = format_of(entries)
    without_text = [entry["id"] for entry in entries if not answer_format.text(entry)]
    entries = [entry for entry in entries if entry["id"] not in without_text]
    estimate = estimate_usd(entries)
    print(json.dumps({"reasons": len(entries), "without_text": without_text, "calls": 2 * len(entries), "estimate_usd": round(estimate, 3), "spent_usd": arguments.spent_usd}), flush=True)
    if arguments.spent_usd + estimate > answer_format.budget_usd:
        raise ExecutionBlocked("예상 비용이 상한을 넘습니다")
    if arguments.estimate:
        return
    configuration = {
        "mode": RunMode.LIVE.value, "case_ids": [entry["id"] for entry in entries], "max_calls": {Operation.JUDGE.value: MAX_CALLS},
        "timeout_seconds": 180, "model": MODEL, "max_output_tokens": MAX_OUTPUT_TOKENS,
        "parameters": {"judge_base_url": "https://api.openai.com/v1", "budget_usd": answer_format.budget_usd, "ragas": version("ragas"),
                       "rules_sha256": digest(HERE / answer_format.rules), "reasons_sha256": digest(arguments.reasons)},
    }
    arguments.output.mkdir(parents=True)
    (arguments.output / "configuration.json").write_text(json.dumps(configuration, ensure_ascii=False, indent=2), encoding="utf-8")
    control = RunControl(ExecutionSettings.from_document(configuration, configuration_sha256=canonical_digest(configuration)),
                         arguments.output / "attempts.jsonl")
    scored = []
    async with judge_client(control, api_key=os.environ["OPENAI_API_KEY"]) as client:
        llm = BudgetedRagasLlm(control, client, arguments.spent_usd, answer_format.budget_usd)
        try:
            for entry in entries:
                scored.append(await score(llm, entry))
                print(entry["id"], round(scored[-1]["score"], 3), f"${llm.spent_usd:.3f}", flush=True)
        finally:
            document = {
                "mean": statistics.fmean(row["score"] for row in scored) if scored else None, "target": answer_format.target, "scored": len(scored),
                "without_text": without_text,
                "calls": control.counts[Operation.JUDGE], "retries": llm.retries, "spent_usd": llm.spent_usd, "results": scored,
            }
            (arguments.output / "faithfulness.json").write_text(json.dumps(document, ensure_ascii=False, indent=1), encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reasons", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--spent-usd", type=float, required=True)
    parser.add_argument("--estimate", action="store_true")
    asyncio.run(main(parser.parse_args()))
