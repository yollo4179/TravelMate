"""배포 이미지의 검색 서버를 그대로 띄우되, 임베딩과 리랭킹 모델만 이미 떠 있는 서버에 맡긴다."""
import os
import sys
import types

import uvicorn
from transformers import AutoTokenizer

sys.path.insert(0, "/app")
from app.config import MODEL_NAME_RERANKER  # noqa: E402
from model_server import ModelServer  # noqa: E402

EMBEDDING_DIMENSION = 1024

models = ModelServer(os.environ["MODEL_SERVER_URL"], lambda stage, milliseconds: None)


def rerank(query: str, texts: list[str], wait_ms: float = 0.0) -> list[float]:
    return models.post("/rerank", {"query": query, "texts": texts})["scores"]


sys.modules["app.embedder"] = types.SimpleNamespace(embedder=types.SimpleNamespace(
    device="http",
    embed=lambda texts: models.post("/embed", {"texts": texts})["embeddings"],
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
        max_length=int(os.environ.get("RERANK_MAX_LENGTH", "1024")),
    ),
    rerank=rerank,
))

if __name__ == "__main__":
    uvicorn.run("app.main:app", host="0.0.0.0", port=8000, workers=1)
