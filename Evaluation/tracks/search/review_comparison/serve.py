"""설정 파일에 적은 방식마다 같은 검색 코드로 검색 서버를 연다. DB는 읽기만 한다.

임베딩과 리랭킹은 이미 떠 있는 검색 서버(MODEL_SERVER_URL)를 불러 모델을 한 벌 더 올리지 않는다.
리랭킹에 걸린 시간은 /out/rerank-times.jsonl에 방식별로, 단계별 시간은 요청 ID와 함께 /out/stage-times.jsonl에 남긴다.
사용법: python serve.py <설정 json>. 환경 변수: DATABASE_URL_PREFIX(DB 이름 앞까지), MODEL_SERVER_URL.
"""
from __future__ import annotations

import asyncio
from contextvars import ContextVar
import json
import os
from pathlib import Path
import sys
import time
import types
from typing import Any

from opentelemetry import trace
from opentelemetry.sdk.trace import ReadableSpan, SpanProcessor, TracerProvider
from transformers import AutoTokenizer

from model_server import ModelServer

sys.path.insert(0, str(Path(__file__).resolve().parents[4] / "embedding-server"))
from app.config import MODEL_NAME_RERANKER  # noqa: E402

EMBEDDING_DIMENSION = 1024
RERANK_TIMES = Path("/out/rerank-times.jsonl")
STAGE_TIMES = Path("/out/stage-times.jsonl")
WARM_UP = "warm-up"
current_request: ContextVar[str] = ContextVar("current_request", default=WARM_UP)
current_configuration: ContextVar[str] = ContextVar("current_configuration", default=WARM_UP)
RERANK_MAX_LENGTH = int(os.environ.get("RERANK_MAX_LENGTH", "1024"))


def record_stage(stage: str, milliseconds: float) -> None:
    """질문과 좌표는 남기지 않는다. 요청 ID, 단계 이름, 걸린 시간만 적는다."""
    with STAGE_TIMES.open("a", encoding="utf-8") as output:
        output.write(json.dumps({"request_id": current_request.get(), "stage": stage, "milliseconds": milliseconds}) + "\n")


class StageTimes(SpanProcessor):
    """검색 코드가 이미 단계마다 여는 span의 이름과 시간만 적는다. span에 든 질문은 읽지 않는다."""

    def on_end(self, span: ReadableSpan) -> None:
        record_stage(span.name, (span.end_time - span.start_time) / 1_000_000)


model_server = ModelServer(os.environ["MODEL_SERVER_URL"], record_stage)


def timed_rerank(query: str, texts: list[str], wait_ms: float = 0.0) -> list[float]:
    started_at = time.perf_counter()
    scores = model_server.post("/rerank", {"query": query, "texts": texts})["scores"]
    entry = {"configuration": current_configuration.get(), "places": len(texts), "milliseconds": (time.perf_counter() - started_at) * 1000}
    with RERANK_TIMES.open("a", encoding="utf-8") as output:
        output.write(json.dumps(entry) + "\n")
    return scores


def use_running_models() -> None:
    sys.modules["app.embedder"] = types.SimpleNamespace(embedder=types.SimpleNamespace(
        device="http",
        embed=lambda texts: model_server.post("/embed", {"texts": texts})["embeddings"],
        getDimension=lambda: EMBEDDING_DIMENSION,
    ))
    sys.modules["app.reranker"] = types.SimpleNamespace(reranker=types.SimpleNamespace(
        device="http",
        model_name=MODEL_NAME_RERANKER,
        batch_size=1,
        batch_count=lambda count: count,
        execution_mode="http",
        model=types.SimpleNamespace(
            tokenizer=AutoTokenizer.from_pretrained(MODEL_NAME_RERANKER),
            max_length=RERANK_MAX_LENGTH,
        ),
        rerank=timed_rerank,
    ))


async def main(configurations: list[dict[str, Any]]) -> None:
    use_running_models()
    import asyncpg
    from app.grpc_server import start_grpc_server
    from app.contextual.candidate_selection import CandidateMode
    from app.recommendation_search import RecommendationSearch

    class NamedSearch(RecommendationSearch):
        """어느 방식, 어느 요청의 시간인지 알 수 있게 요청마다 방식 이름과 요청 ID를 남긴다."""

        async def recommend(self, payload: dict[str, Any], request_id: str, context_version: int) -> dict[str, Any]:
            current_configuration.set(self.configuration_name)
            current_request.set(request_id)
            return await super().recommend(payload, request_id, context_version)

    provider = TracerProvider()
    provider.add_span_processor(StageTimes())
    trace.set_tracer_provider(provider)
    for times in (RERANK_TIMES, STAGE_TIMES):
        times.unlink(missing_ok=True)
    # 처음 부르는 요청은 GPU 준비 시간이 섞여 느리므로 한 번 부르고 시작한다.
    timed_rerank("준비", ["준비"] * 45)

    servers = []
    for configuration in configurations:
        pool = await asyncpg.create_pool(
            os.environ["DATABASE_URL_PREFIX"] + configuration["database"],
            min_size=1,
            max_size=2,
            server_settings={"default_transaction_read_only": "on"},
        )
        search = NamedSearch(pool)
        search.configuration_name = configuration["name"]
        search.candidate_mode = CandidateMode(configuration.get("candidates", CandidateMode.NEAREST_CHUNK))
        search.review_min_similarity = configuration["review_min_similarity"]
        server, _ = await start_grpc_server(search, f"0.0.0.0:{configuration['port']}")
        servers.append(server)
    print("READY", flush=True)
    await asyncio.gather(*(server.wait_for_termination() for server in servers))


if __name__ == "__main__":
    asyncio.run(main(json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))["configurations"]))
