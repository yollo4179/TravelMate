"""설정 파일에 적은 방식마다 같은 검색 코드로 검색 서버를 연다. DB는 읽기만 한다.

임베딩과 리랭킹은 이미 떠 있는 검색 서버(MODEL_SERVER_URL)를 불러 모델을 한 벌 더 올리지 않는다.
리랭킹에 걸린 시간은 /out/rerank-times.jsonl에 방식별로 남긴다.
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
import urllib.request
from typing import Any

from transformers import AutoTokenizer

sys.path.insert(0, str(Path(__file__).resolve().parents[4] / "embedding-server"))
from app.config import MODEL_NAME_RERANKER  # noqa: E402

EMBEDDING_DIMENSION = 1024
RERANK_TIMES = Path("/out/rerank-times.jsonl")
current_configuration: ContextVar[str] = ContextVar("current_configuration", default="warm-up")
RERANK_MAX_LENGTH = int(os.environ.get("RERANK_MAX_LENGTH", "1024"))


def post(path: str, body: dict[str, Any]) -> dict[str, Any]:
    request = urllib.request.Request(
        os.environ["MODEL_SERVER_URL"] + path,
        json.dumps(body).encode(),
        {"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=300) as response:
        return json.load(response)


def timed_rerank(query: str, texts: list[str], wait_ms: float = 0.0) -> list[float]:
    started_at = time.perf_counter()
    scores = post("/rerank", {"query": query, "texts": texts})["scores"]
    entry = {"configuration": current_configuration.get(), "places": len(texts), "milliseconds": (time.perf_counter() - started_at) * 1000}
    with RERANK_TIMES.open("a", encoding="utf-8") as output:
        output.write(json.dumps(entry) + "\n")
    return scores


def use_running_models() -> None:
    sys.modules["app.embedder"] = types.SimpleNamespace(embedder=types.SimpleNamespace(
        device="http",
        embed=lambda texts: post("/embed", {"texts": texts})["embeddings"],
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
        """어느 방식의 리랭킹 시간인지 알 수 있게 요청마다 방식 이름을 남긴다."""

        async def recommend(self, *arguments: Any) -> dict[str, Any]:
            current_configuration.set(self.configuration_name)
            return await super().recommend(*arguments)

    RERANK_TIMES.unlink(missing_ok=True)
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
