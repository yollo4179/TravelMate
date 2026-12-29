"""질의 하나로 장소를 찾고 순위를 매기는 추천 검색.

Kafka 작업자와 gRPC 서버가 같은 검색을 쓰도록 전달 방식과 떼어 둔 클래스다.
"""
import json
import os
import time
import uuid
from datetime import UTC, datetime
from enum import StrEnum
from itertools import zip_longest
from typing import Any

from anyio import to_thread
from opentelemetry.context import Context
from opentelemetry.trace.propagation.tracecontext import TraceContextTextMapPropagator

from app.embedder import embedder
from app.observability import tracer
from app.reranker import reranker
from app.contextual.candidate_selection import MAX_REVIEW_CANDIDATES, CandidateMode, CandidateScope, resolve_candidate_selection
from app.contextual.metadata_filter import PlaceMetadataFilter
from app.contextual.observation_search import ObservationFilter
from app.contextual.retrieval import resolve_retrieval_strategy
from app.contextual.relation_vectors import RelationRetrievalMode
from app.contextual.original_fields import OriginalEvidenceMode, attach_original_fields
from app.contextual.result_mapping import result_item
from app.contextual.contracts import SourceType
from app.contextual.excerpts import VISIT_TOPICS, ReviewedExcerptModule
from app.contextual.ranking import EvidenceCount, evidence_document, one_per_linked_place
from app.contextual.rerank_input import RerankInputMode, resolve_rerank_input

RETRIEVE_TOP_K = 30
# 도보 시간을 넘긴 장소 대신 다음 순위를 볼 수 있게 후보를 모두 돌려줄 수 있어야 한다.
MAX_RECOMMENDATION_LIMIT = RETRIEVE_TOP_K + MAX_REVIEW_CANDIDATES


class RankingMode(StrEnum):
    RERANKED = "RERANKED"
    SEMANTIC_ONLY = "SEMANTIC_ONLY"


def trace_parent(payload: dict[str, Any]) -> Context:
    """요청에 실린 W3C trace context를 꺼내 검색 span을 호출한 쪽 span 아래에 잇는다."""
    headers = {name: payload[name] for name in ("traceparent", "tracestate") if payload.get(name)}
    return TraceContextTextMapPropagator().extract(headers)


def _traceable_filters(filters: dict[str, Any]) -> dict[str, Any]:
    """범위의 중심은 사용자의 현재 위치일 수 있어 추적 기록에 남기지 않는다."""
    area = filters.get("area")
    return {**filters, "area": {key: value for key, value in area.items() if key != "center"}} if area else filters


class RecommendationSearch:
    """메타데이터 필터 → 질의 임베딩 → 벡터 검색 → (선택) 리랭킹 순서로 추천 결과를 만든다.

    database_pool: FastAPI 검색 DB 연결 풀.
    candidate_mode: 가장 가까운 청크로 후보를 뽑을지, 기본 설명 후보에 관련 후기 후보를 더할지.
    review_min_similarity: 후기를 리랭커에 붙이거나 후기로 후보를 더하는 최소 질문 유사도. 0이면 가장 가까운 후기를 늘 붙인다.
    rerank_input_mode: 리랭커에 기본 설명과 후기를 함께 넣을지, 가장 가까운 청크만 넣을지.
    evidence_count: 가장 가까운 청크를 넣는 방식에서 장소마다 붙일 청크 수.
    use_relation_vectors: 관계 벡터도 검색에 쓸지 여부.
    original_evidence_mode: 검색 뒤 원문 필드를 붙일지 여부.
    """

    def __init__(self, database_pool: Any) -> None:
        self.database_pool = database_pool
        self.evidence_count = EvidenceCount(int(os.environ.get("CONTEXTUAL_RERANK_EVIDENCE_PER_PLACE", "1")))
        self.rerank_input_mode = RerankInputMode(os.environ.get("CONTEXTUAL_RERANK_INPUT", RerankInputMode.BASE_AND_REVIEW))
        self.review_min_similarity = float(os.environ.get("CONTEXTUAL_REVIEW_MIN_SIMILARITY", "0"))
        if not 0 <= self.review_min_similarity <= 1:
            raise ValueError("CONTEXTUAL_REVIEW_MIN_SIMILARITY는 0부터 1까지입니다")
        self.candidate_mode = CandidateMode(os.environ.get("CONTEXTUAL_CANDIDATES", CandidateMode.NEAREST_CHUNK))
        if self.candidate_mode == CandidateMode.BASE_THEN_REVIEW and self.rerank_input_mode != RerankInputMode.BASE_AND_REVIEW:
            raise ValueError("CONTEXTUAL_CANDIDATES=base-then-review는 CONTEXTUAL_RERANK_INPUT=base-and-review여야 합니다")
        if self.rerank_input_mode == RerankInputMode.BASE_AND_REVIEW and self.evidence_count != EvidenceCount.ONE:
            raise ValueError("CONTEXTUAL_RERANK_EVIDENCE_PER_PLACE를 늘리려면 CONTEXTUAL_RERANK_INPUT=nearest-chunk여야 합니다")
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
            pipeline_span.set_attribute("search.filters", json.dumps(_traceable_filters(payload.get("filters", {})), ensure_ascii=False))

            with tracer().start_as_current_span("database.metadata_filter") as metadata_span:
                eligible_ids = await self._eligible_place_ids(payload)
                metadata_span.set_attribute("search.eligible_place_count", len(eligible_ids))
            # Freeze eligibility for this request; filters are also rechecked during vector lookup.
            payload = {**payload, "eligible_place_ids": eligible_ids}
            candidate_mode = getattr(self, "candidate_mode", CandidateMode.NEAREST_CHUNK)
            pipeline_span.set_attribute("search.candidate_mode", candidate_mode.value)
            ranked = await self._rank_query(payload, ranking_mode, candidate_mode)
            candidate_count = len(ranked)
            spoken = payload.get("spoken_query")
            if isinstance(spoken, str) and spoken.strip() and spoken.strip() != query.strip():
                spoken_ranked = await self._rank_query({**payload, "query": spoken}, ranking_mode, candidate_mode)
                ranked = [entry for pair in zip_longest(ranked, spoken_ranked) for entry in pair if entry is not None]
                candidate_count = len({place["place_id"] for place, _ in ranked})
            pipeline_span.set_attribute("search.candidate_count", candidate_count)
            rerank_status = "EMPTY"
            if ranked:
                rerank_status = "APPLIED" if ranking_mode == RankingMode.RERANKED else "SKIPPED"
            # 자르기 전에 겹친 장소를 빼야 빈자리가 다음 순위로 채워진다.
            final = one_per_linked_place(ranked)[: payload["limit"]]
            items = [self._to_result_item(row, rank, score) for rank, (row, score) in enumerate(final, 1)]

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
                "candidate_count": candidate_count,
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

    async def _rank_query(
        self,
        payload: dict[str, Any],
        ranking_mode: RankingMode,
        candidate_mode: CandidateMode,
    ) -> list[tuple[dict[str, Any], float | None]]:
        query = payload["query"]
        eligible_ids = payload["eligible_place_ids"]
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
        observation = ObservationFilter.from_mapping(payload.get("filters", {}).get("observation"))
        selection = resolve_candidate_selection(candidate_mode, observation)
        candidates = await selection.execute(self, payload, vector) if eligible_ids else []

        if candidates and ranking_mode == RankingMode.RERANKED:
            evidence_count = getattr(self, "evidence_count", EvidenceCount.ONE)
            input_mode = getattr(self, "rerank_input_mode", RerankInputMode.NEAREST_CHUNK)
            input_strategy = resolve_rerank_input(input_mode, observation)
            inputs = await input_strategy.build(self, reranker, query, candidates, vector, observation)
            texts = [entry.text for entry in inputs]
            reranking_started_at = time.perf_counter()
            with tracer().start_as_current_span("reranking.model_inference") as reranking_span:
                reranking_span.set_attribute("reranking.device", reranker.device)
                reranking_span.set_attribute("reranking.model", reranker.model_name)
                reranking_span.set_attribute("reranking.query", query)
                reranking_span.set_attribute("reranking.candidate_count", len(texts))
                reranking_span.set_attribute("reranking.evidence_per_place", int(evidence_count))
                reranking_span.set_attribute("reranking.input_mode", input_mode.value)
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
            return input_strategy.rank(self, candidates, inputs, scores)
        return [(row, None) for row in candidates]

    async def _eligible_place_ids(self, payload: dict[str, Any]) -> list[int]:
        return await PlaceMetadataFilter.build(payload.get("filters", {})).execute(self.database_pool)

    async def _retrieve_candidates(
        self,
        payload: dict[str, Any],
        vector: str,
        scope: "CandidateScope | None" = None,
        limit: int | None = None,
    ) -> list[dict[str, Any]]:
        top_k = limit or RETRIEVE_TOP_K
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
        chunk_scope = scope.chunk_sql(parameters) if scope else ""
        conditions.extend(scope.place_conditions(parameters) if scope else [])
        parameters.extend([vector, top_k])
        vector_parameter, limit_parameter = len(parameters) - 1, len(parameters)
        query = f"""
            WITH eligible_places AS MATERIALIZED (
                SELECT * FROM place_embeddings WHERE {' AND '.join(metadata.conditions)}
            )
            SELECT place_id, parent_place_id, source_version, latest_seen_version, name,
                   CASE WHEN evidence IS NOT NULL THEN
                       (evidence->>'context_text') || E'\n\n' || (evidence->>'chunk_text')
                       ELSE description END AS description,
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
                    WHERE a.place_id = p.place_id AND {retrieval.active_role} AND {retrieval.embedding} IS NOT NULL {retrieval.observation} {chunk_scope}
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
            retrieval_span.set_attribute("search.top_k", top_k)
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

    async def _retrieve_base_and_review(self, candidates: list[dict[str, Any]], vector: str) -> list[dict[str, Any]]:
        """후보 장소마다 질문과 가장 가까운 기본 설명 하나와 방문 후기 하나를 읽는다. 후기가 없으면 비워 둔다.

        순위는 가장 가까운 설명 하나로 매기지만, 근거로는 설명 전부를 준다. 긴 설명은 여러 청크로 나뉘어 있어
        하나만 주면 "도심에 있다" 같은 마지막 한 문장만 전달될 수 있다.
        """
        def chunks(condition: str) -> str:
            return f"""
                SELECT c.document || jsonb_build_object('context_version', a.context_version,
                           'metadata', s.document->'metadata') AS document,
                       1 - (c.embedding <=> $1::vector) AS score, r.source_id, r.start_offset, a.slot
                FROM place_active_chunks a
                JOIN retrieval_chunk_contexts c USING(chunk_id, context_version)
                JOIN retrieval_chunks r USING(chunk_id)
                JOIN retrieval_source_versions s USING(source_id, source_version)
                WHERE a.place_id = p.place_id AND a.role = 'subject' AND c.embedding IS NOT NULL AND {condition}
            """

        def nearest(condition: str) -> str:
            return f"SELECT * FROM ({chunks(condition)}) found ORDER BY score DESC, slot LIMIT 1"

        is_base = "c.document->>'source_type' = $3 AND c.document->'generation'->>'provider' IS DISTINCT FROM $4"
        is_review = "c.document->'generation'->>'provider' = $4 AND c.document->'generation'->>'aspect' = ANY($5::text[])"
        query = f"""
            SELECT p.place_id, p.source_version, p.name, p.description, base.document AS evidence,
                   COALESCE(base.score, 1 - (p.embedding <=> $1::vector)) AS semantic_score,
                   review.document AS review, review.score AS review_score, whole.documents AS descriptions
            FROM place_embeddings p
            LEFT JOIN LATERAL ({nearest(is_base)}) base ON true
            LEFT JOIN LATERAL ({nearest(is_review)}) review ON true
            LEFT JOIN LATERAL (
                SELECT jsonb_agg(document || jsonb_build_object('semantic_score', score) ORDER BY source_id, start_offset) AS documents
                FROM ({chunks(is_base)}) found
            ) whole ON true
            WHERE p.place_id = ANY($2::bigint[]) AND p.document_status = 'READY'
              AND p.source_version = p.latest_seen_version
        """
        with tracer().start_as_current_span("database.base_and_review_search"):
            async with self.database_pool.acquire() as connection:
                rows = await connection.fetch(
                    query,
                    vector,
                    [candidate["place_id"] for candidate in candidates],
                    SourceType.TOURAPI.value,
                    ReviewedExcerptModule.PROVIDER,
                    [topic.value for topic in VISIT_TOPICS],
                )
        return await self._attach_original_fields([dict(row) for row in rows], None)

    async def place_texts(self, place_ids: list[int]) -> dict[int, list[str]]:
        """장소마다 지금 검색에 쓰는 설명과 후기 원문 전부. 모르는 장소는 빠진다."""
        query = """
            SELECT p.place_id, p.description,
                   array_agg(r.chunk_text ORDER BY a.slot) FILTER (WHERE r.chunk_text IS NOT NULL) AS chunks
            FROM place_embeddings p
            LEFT JOIN place_active_chunks a ON a.place_id = p.place_id AND a.role = 'subject'
            LEFT JOIN retrieval_chunks r USING(chunk_id)
            WHERE p.place_id = ANY($1::bigint[]) AND p.document_status = 'READY' AND p.source_version = p.latest_seen_version
            GROUP BY p.place_id, p.description
        """
        async with self.database_pool.acquire() as connection:
            rows = await connection.fetch(query, place_ids)
        return {row["place_id"]: list(dict.fromkeys(text for text in [row["description"], *(row["chunks"] or [])] if text)) for row in rows}

    async def place_reviews(self, query: str, place_ids: list[int], limit_per_place: int) -> dict[int, list[dict[str, Any]]]:
        """장소마다 저장된 방문 후기를 질문과 가까운 순서로 돌려준다. 같은 문장은 한 번만 담는다. 후기가 없는 장소는 빠진다."""
        if not place_ids:
            return {}
        embedding = (await to_thread.run_sync(lambda: embedder.embed([query])))[0]
        sql = """
            SELECT a.place_id, c.document || jsonb_build_object('context_version', a.context_version,
                       'metadata', s.document->'metadata') AS document,
                   1 - (c.embedding <=> $1::vector) AS score
            FROM place_active_chunks a
            JOIN place_embeddings p USING(place_id)
            JOIN retrieval_chunk_contexts c USING(chunk_id, context_version)
            JOIN retrieval_chunks r USING(chunk_id)
            JOIN retrieval_source_versions s ON s.source_id = r.source_id AND s.source_version = r.source_version
            WHERE a.place_id = ANY($2::bigint[]) AND a.role = 'subject' AND c.embedding IS NOT NULL
              AND p.document_status = 'READY' AND p.source_version = p.latest_seen_version
              AND c.document->'generation'->>'provider' = $3 AND c.document->'generation'->>'aspect' = ANY($4::text[])
            ORDER BY c.embedding <=> $1::vector, a.slot
        """
        async with self.database_pool.acquire() as connection:
            rows = await connection.fetch(
                sql,
                "[" + ",".join(map(str, embedding)) + "]",
                place_ids,
                ReviewedExcerptModule.PROVIDER,
                [topic.value for topic in VISIT_TOPICS],
            )
        reviews: dict[int, dict[str, dict[str, Any]]] = {}
        for row in rows:
            document = evidence_document(row["document"])
            reviews.setdefault(row["place_id"], {}).setdefault(document["chunk_text"], {**document, "semantic_score": float(row["score"])})
        return {place_id: list(found.values())[:limit_per_place] for place_id, found in reviews.items()}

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
