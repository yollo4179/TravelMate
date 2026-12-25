"""질의 하나로 장소를 찾고 순위를 매기는 추천 검색.

Kafka 작업자와 gRPC 서버가 같은 검색을 쓰도록 전달 방식과 떼어 둔 클래스다.
"""
import json
import os
import time
import uuid
from datetime import UTC, datetime
from enum import StrEnum
from typing import Any

from anyio import to_thread
from opentelemetry.context import Context
from opentelemetry.trace.propagation.tracecontext import TraceContextTextMapPropagator

from app.embedder import embedder
from app.observability import tracer
from app.reranker import reranker
from app.contextual.metadata_filter import PlaceMetadataFilter
from app.contextual.observation_search import ObservationFilter
from app.contextual.retrieval import resolve_retrieval_strategy
from app.contextual.relation_vectors import RelationRetrievalMode
from app.contextual.original_fields import OriginalEvidenceMode, attach_original_fields
from app.contextual.result_mapping import result_item
from app.contextual.ranking import EvidenceCount, build_pairs, rank_places, validate_token_budget

RETRIEVE_TOP_K = 30
MAX_RECOMMENDATION_LIMIT = 20


class RankingMode(StrEnum):
    RERANKED = "RERANKED"
    SEMANTIC_ONLY = "SEMANTIC_ONLY"


def trace_parent(payload: dict[str, Any]) -> Context:
    """요청에 실린 W3C trace context를 꺼내 검색 span을 호출한 쪽 span 아래에 잇는다."""
    headers = {name: payload[name] for name in ("traceparent", "tracestate") if payload.get(name)}
    return TraceContextTextMapPropagator().extract(headers)


class RecommendationSearch:
    """메타데이터 필터 → 질의 임베딩 → 벡터 검색 → (선택) 리랭킹 순서로 추천 결과를 만든다.

    database_pool: FastAPI 검색 DB 연결 풀.
    evidence_count: 리랭킹 때 장소마다 붙일 근거 청크 수.
    use_relation_vectors: 관계 벡터도 검색에 쓸지 여부.
    original_evidence_mode: 검색 뒤 원문 필드를 붙일지 여부.
    """

    def __init__(self, database_pool: Any) -> None:
        self.database_pool = database_pool
        self.evidence_count = EvidenceCount(int(os.environ.get("CONTEXTUAL_RERANK_EVIDENCE_PER_PLACE", "1")))
        self.use_relation_vectors = RelationRetrievalMode(os.environ.get("CONTEXTUAL_RELATION_RETRIEVAL", RelationRetrievalMode.CHUNK_ONLY.value)) == RelationRetrievalMode.CHUNK_AND_RELATION
        self.original_evidence_mode = OriginalEvidenceMode(os.environ.get("PRESERVED_ORIGINAL_EVIDENCE", OriginalEvidenceMode.DISABLED))

    async def recommend(self, payload: dict[str, Any], request_id: str, context_version: int) -> dict[str, Any]:
        """검색 요청 payload를 받아 RECOMMENDATION_COMPLETED 결과 dict를 돌려준다. 잘못된 요청은 ValueError."""
        if not isinstance(payload.get("query"), str) or not payload["query"].strip():
            raise ValueError("Recommendation query must not be empty")
        if not 1 <= int(payload["limit"]) <= MAX_RECOMMENDATION_LIMIT:
            raise ValueError("Recommendation limit is outside the supported range")
        parent_context = trace_parent(payload)
        pipeline_started_at = time.perf_counter()
        query = payload["query"]
        ranking_mode = RankingMode(payload["ranking_mode"])

        with tracer().start_as_current_span(
            "recommendation.pipeline",
            context=parent_context,
        ) as pipeline_span:
            pipeline_span.set_attribute("search.query", query)
            pipeline_span.set_attribute("search.ranking_mode", ranking_mode.value)
            pipeline_span.set_attribute("search.limit", int(payload["limit"]))
            pipeline_span.set_attribute("search.top_k", RETRIEVE_TOP_K)
            pipeline_span.set_attribute("search.filters", json.dumps(payload.get("filters", {}), ensure_ascii=False))

            with tracer().start_as_current_span("database.metadata_filter") as metadata_span:
                eligible_ids = await self._eligible_place_ids(payload)
                metadata_span.set_attribute("search.eligible_place_count", len(eligible_ids))
            # Freeze eligibility for this request; filters are also rechecked during vector lookup.
            payload = {**payload, "eligible_place_ids": eligible_ids}
            embedding_started_at = time.perf_counter()
            with tracer().start_as_current_span("embedding.model_inference") as embedding_span:
                embedding_span.set_attribute("embedding.device", embedder.device)
                embedding_span.set_attribute("embedding.text_count", 1 if eligible_ids else 0)
                embedding_span.set_attribute("embedding.skipped", not eligible_ids)
                embedding_span.set_attribute("embedding.query", query)
                query_embedding = (await to_thread.run_sync(lambda: embedder.embed([query])))[0] if eligible_ids else []
                embedding_span.set_attribute("embedding.dimension", embedder.getDimension())
                embedding_span.set_attribute(
                    "embedding.elapsed_ms",
                    (time.perf_counter() - embedding_started_at) * 1000,
                )

            vector = "[" + ",".join(map(str, query_embedding)) + "]"
            candidates = await self._retrieve_candidates(payload, vector) if eligible_ids else []
            pipeline_span.set_attribute("search.candidate_count", len(candidates))

            if candidates and ranking_mode == RankingMode.RERANKED:
                evidence_count = getattr(self, "evidence_count", EvidenceCount.ONE)
                observation = ObservationFilter.from_mapping(payload.get("filters", {}).get("observation"))
                if evidence_count != EvidenceCount.ONE and observation is not None:
                    expanded = await self._retrieve_evidence(candidates, vector, evidence_count, observation=observation)
                else:
                    expanded = await self._retrieve_evidence(candidates, vector, evidence_count) if evidence_count != EvidenceCount.ONE else []
                pairs = build_pairs(candidates, expanded, evidence_count)
                texts = [pair.text for pair in pairs]
                if evidence_count != EvidenceCount.ONE:
                    lengths = await to_thread.run_sync(lambda: reranker.input_token_lengths(query, texts))
                    validate_token_budget(pairs, lengths)
                    pipeline_span.set_attribute("reranking.input_tokens", sum(lengths))
                reranking_started_at = time.perf_counter()
                with tracer().start_as_current_span("reranking.model_inference") as reranking_span:
                    reranking_span.set_attribute("reranking.device", reranker.device)
                    reranking_span.set_attribute("reranking.model", reranker.model_name)
                    reranking_span.set_attribute("reranking.query", query)
                    reranking_span.set_attribute("reranking.candidate_count", len(texts))
                    reranking_span.set_attribute("reranking.evidence_per_place", int(evidence_count))
                    reranking_span.set_attribute("reranking.place_count", len(candidates))
                    worker_dispatch_at = time.perf_counter()

                    def run_reranker() -> list[float]:
                        execution_wait_ms = (time.perf_counter() - worker_dispatch_at) * 1000
                        return reranker.rerank(query, texts, execution_wait_ms)

                    scores = await to_thread.run_sync(run_reranker)
                    reranking_span.set_attribute("reranking.score_count", len(scores))
                    reranking_span.set_attribute("reranking.elapsed_ms", (time.perf_counter() - reranking_started_at) * 1000)
                    reranking_span.set_attribute("reranking.batch_size", reranker.batch_size)
                    reranking_span.set_attribute("reranking.batch_count", reranker.batch_count(len(texts)))
                    reranking_span.set_attribute("reranking.execution_mode", reranker.execution_mode)
                    if scores:
                        reranking_span.set_attribute("reranking.score_min", min(scores))
                        reranking_span.set_attribute("reranking.score_max", max(scores))
                ranked = (rank_places(candidates, pairs, scores) if evidence_count != EvidenceCount.ONE else
                          sorted(zip(candidates, scores, strict=True), key=lambda item: item[1], reverse=True))
                items = [self._to_result_item(row, rank, score) for rank, (row, score) in enumerate(ranked[: payload["limit"]], 1)]
                rerank_status = "APPLIED"
            else:
                items = [
                    self._to_result_item(row, rank, None)
                    for rank, row in enumerate(candidates[: payload["limit"]], 1)
                ]
                rerank_status = "SKIPPED" if candidates else "EMPTY"

            pipeline_span.set_attribute("search.returned_count", len(items))
            pipeline_span.set_attribute("reranking.status", rerank_status)
            pipeline_span.set_attribute(
                "search.total_elapsed_ms",
                (time.perf_counter() - pipeline_started_at) * 1000,
            )
            result = {
                "schema_version": 1,
                "event_id": str(uuid.uuid4()),
                "event_type": "RECOMMENDATION_COMPLETED",
                "request_id": request_id,
                "context_version": context_version,
                "status": "COMPLETED",
                "query": query,
                "completed_at": datetime.now(UTC).isoformat(),
                "ranking_mode_requested": ranking_mode.value,
                "ranking_mode_applied": ranking_mode.value,
                "rerank_status": rerank_status,
                "fallback_reason": None,
                "applied_filters": payload.get("filters", {}),
                "candidate_count": len(candidates),
                "returned_count": len(items),
                "items": items,
                "warnings": [],
            }
            output_preview = [
                {
                    "rank": item["rank"],
                    "place_id": item["place_id"],
                    "name": item["name"],
                    "semantic_score": item["semantic_score"],
                    "rerank_score": item["rerank_score"],
                }
                for item in items
            ]
            pipeline_span.set_attribute("search.results_preview", json.dumps(output_preview, ensure_ascii=False))
            return result

    async def _eligible_place_ids(self, payload: dict[str, Any]) -> list[int]:
        return await PlaceMetadataFilter.build(payload.get("filters", {})).execute(self.database_pool)

    async def _retrieve_candidates(self, payload: dict[str, Any], vector: str) -> list[dict[str, Any]]:
        filters = payload.get("filters", {})
        observation = ObservationFilter.from_mapping(filters.get("observation"))
        metadata = PlaceMetadataFilter.build(filters, offset=1)
        conditions = ["retrieval_embedding IS NOT NULL", "1 - (retrieval_embedding <=> $1::vector) >= 0"]
        parameters: list[Any] = [vector, *metadata.parameters]
        if "eligible_place_ids" in payload:
            parameters.append(payload["eligible_place_ids"])
            conditions.append(f"place_id = ANY(${len(parameters)}::bigint[])")

        strategy = resolve_retrieval_strategy(observation, getattr(self, "use_relation_vectors", False) is True)
        retrieval = strategy.build_sql(observation, parameters)
        if observation:
            conditions.append("evidence IS NOT NULL")
        parameters.extend([vector, RETRIEVE_TOP_K])
        vector_parameter, limit_parameter = len(parameters) - 1, len(parameters)
        query = f"""
            WITH eligible_places AS MATERIALIZED (
                SELECT * FROM place_embeddings WHERE {' AND '.join(metadata.conditions)}
            )
            SELECT place_id, source_version, latest_seen_version, name,
                   CASE WHEN evidence IS NOT NULL THEN
                       (evidence->>'context_text') || E'\n\n' || (evidence->>'chunk_text')
                       ELSE COALESCE(search_description, description) END AS description,
                   enrichment_snapshot_id,
                   index_config_version,
                   evidence,
                   region, city, category, source_category, latitude, longitude,
                   tour_content_id, image_url, homepage_url,
                   1 - (retrieval_embedding <=> $1::vector) AS semantic_score
            FROM (
                SELECT p.*, matched.chunk_id, matched.context_version,
                       matched.evidence,
                       COALESCE(matched.chunk_embedding, p.embedding) AS retrieval_embedding
                FROM eligible_places p
                LEFT JOIN LATERAL (
                    SELECT a.chunk_id, a.context_version, {retrieval.embedding} AS chunk_embedding,
                           c.document || jsonb_build_object('context_version', a.context_version,
                               'metadata', s.document->'metadata'){retrieval.evidence_extension} AS evidence
                    FROM place_active_chunks a
                    JOIN retrieval_chunk_contexts c USING(chunk_id, context_version)
                    JOIN retrieval_chunks r USING(chunk_id)
                    JOIN retrieval_source_versions s USING(source_id, source_version)
                    {retrieval.vector_join}
                    WHERE a.place_id = p.place_id AND {retrieval.active_role} AND {retrieval.embedding} IS NOT NULL {retrieval.observation}
                    ORDER BY {retrieval.embedding} <=> $1::vector, a.slot, {retrieval.relation_index} NULLS FIRST LIMIT 1
                ) matched ON true
            ) indexed_places
            WHERE {' AND '.join(conditions)}
            ORDER BY retrieval_embedding <=> ${vector_parameter}::vector, place_id
            LIMIT ${limit_parameter}
        """
        retrieval_started_at = time.perf_counter()
        with tracer().start_as_current_span("database.pgvector_search") as retrieval_span:
            retrieval_span.set_attribute("db.system", "postgresql")
            retrieval_span.set_attribute("db.operation.name", "SELECT")
            retrieval_span.set_attribute("db.collection.name", "place_embeddings")
            retrieval_span.set_attribute("search.top_k", RETRIEVE_TOP_K)
            async with self.database_pool.acquire() as connection:
                rows = await connection.fetch(query, *parameters)
            retrieval_span.set_attribute("search.candidate_count", len(rows))
            retrieval_span.set_attribute(
                "search.retrieval_elapsed_ms",
                (time.perf_counter() - retrieval_started_at) * 1000,
            )
        documents = [dict(row) for row in rows]
        return await self._attach_original_fields(strategy.scope_rows(documents, observation), observation)

    async def _retrieve_evidence(
        self,
        candidates: list[dict[str, Any]],
        vector: str,
        count: EvidenceCount,
        *,
        observation: ObservationFilter | None = None,
    ) -> list[dict[str, Any]]:
        if not candidates:
            return []
        # 장소 후보를 다시 뽑지 않아 근거 수 비교에서 후보 집합이 바뀌지 않게 한다.
        parameters = [vector, [candidate["place_id"] for candidate in candidates], int(count)]
        strategy = resolve_retrieval_strategy(observation, getattr(self, "use_relation_vectors", False) is True)
        retrieval = strategy.build_sql(observation, parameters)
        required_evidence_sql = "AND matched.evidence IS NOT NULL" if observation else ""
        query = f"""
            SELECT p.place_id, p.source_version, matched.evidence,
                   COALESCE(matched.semantic_score, 1 - (p.embedding <=> $1::vector)) AS semantic_score
            FROM place_embeddings p
            LEFT JOIN LATERAL (
                SELECT c.document || jsonb_build_object('context_version', a.context_version,
                           'metadata', s.document->'metadata'){retrieval.evidence_extension} AS evidence,
                       1 - ({retrieval.embedding} <=> $1::vector) AS semantic_score, a.slot,
                       {retrieval.relation_index} AS relation_index
                FROM place_active_chunks a
                JOIN retrieval_chunk_contexts c USING(chunk_id, context_version)
                JOIN retrieval_chunks r USING(chunk_id)
                JOIN retrieval_source_versions s USING(source_id, source_version)
                {retrieval.vector_join}
                WHERE a.place_id=p.place_id AND {retrieval.active_role} AND {retrieval.embedding} IS NOT NULL {retrieval.observation}
                ORDER BY {retrieval.embedding} <=> $1::vector, a.slot, {retrieval.relation_index} NULLS FIRST LIMIT $3
            ) matched ON true
            WHERE p.place_id=ANY($2::bigint[]) AND p.document_status='READY'
              AND p.source_version=p.latest_seen_version
              {required_evidence_sql}
            ORDER BY p.place_id, matched.semantic_score DESC, matched.slot, matched.relation_index NULLS FIRST
        """
        with tracer().start_as_current_span("database.contextual_evidence_search"):
            async with self.database_pool.acquire() as connection:
                rows = await connection.fetch(query, *parameters)
        documents = [dict(row) for row in rows]
        return await self._attach_original_fields(strategy.scope_rows(documents, observation), observation)

    async def _attach_original_fields(
        self,
        candidates: list[dict[str, Any]],
        observation: ObservationFilter | None,
    ) -> list[dict[str, Any]]:
        if observation is not None or getattr(self, "original_evidence_mode", OriginalEvidenceMode.DISABLED) != OriginalEvidenceMode.POST_RETRIEVAL:
            return candidates
        return await attach_original_fields(self.database_pool, candidates)

    @staticmethod
    def _to_result_item(candidate: dict[str, Any], rank: int, rerank_score: float | None) -> dict[str, Any]:
        return result_item(candidate, rank, rerank_score)
