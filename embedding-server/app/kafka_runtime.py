import asyncio
import json
import logging
import os
from pathlib import Path
import uuid
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime
from enum import StrEnum
from typing import Any

from aiokafka import AIOKafkaConsumer, AIOKafkaProducer
from anyio import to_thread

from app.embedder import embedder
from app.observability import tracer
# RankingMode·RETRIEVE_TOP_K는 평가 도구가 이 모듈에서 가져가므로 계속 노출한다.
from app.recommendation_search import MAX_RECOMMENDATION_LIMIT, RETRIEVE_TOP_K, RankingMode, RecommendationSearch, trace_parent  # noqa: F401
from app.enrichment.contracts import ExistingPlace
from app.enrichment.repository import latest_snapshot
from app.contextual.pipeline import tourapi_chunks, select_active, index_embedding_inputs
from app.contextual.repository import desired_chunks, activate_chunks, preserve_chunks, store_relation_embeddings, reviewed_excerpt_chunks
from app.contextual.selection import ActiveSelectionVersion, DEFAULT_ACTIVE_SELECTION
from app.contextual.contracts import MIN_TARGET_ACTIVE_CHUNKS
from app.contextual.relation_vectors import relation_embedding_inputs
from app.contextual.artifacts import archive_index_input

LOGGER = logging.getLogger(__name__)


class PlaceEventType(StrEnum):
    UPSERTED = "PLACE_UPSERTED"
    DELETED = "PLACE_DELETED"


class KafkaRuntime(RecommendationSearch):
    """Kafka로 장소 변경과 추천 요청을 받아 처리하는 작업자. 추천 검색 자체는 RecommendationSearch가 한다."""
    # Class default so runtimes built without __init__ (index-path tests) keep the existing selection.
    active_selection: ActiveSelectionVersion = DEFAULT_ACTIVE_SELECTION

    def __init__(self, database_pool: Any) -> None:
        super().__init__(database_pool)
        self.active_selection = ActiveSelectionVersion(os.environ.get("CONTEXTUAL_ACTIVE_SELECTION", DEFAULT_ACTIVE_SELECTION.value))
        self.bootstrap_servers = os.environ["KAFKA_BOOTSTRAP_SERVERS"]
        self.place_changes_topic = os.environ.get(
            "KAFKA_PLACE_CHANGES_TOPIC",
            "travelmate.place-changes.v1",
        )
        self.request_topic = os.environ.get(
            "KAFKA_RECOMMENDATION_REQUESTS_TOPIC",
            "travelmate.recommendation-requests.v1",
        )
        self.result_topic = os.environ.get(
            "KAFKA_RECOMMENDATION_RESULTS_TOPIC",
            "travelmate.recommendation-results.v1",
        )
        self.producer = AIOKafkaProducer(
            bootstrap_servers=self.bootstrap_servers,
            enable_idempotence=True,
            value_serializer=lambda value: json.dumps(
                value,
                ensure_ascii=False,
                allow_nan=False,
                separators=(",", ":"),
            ).encode("utf-8"),
        )
        self.place_consumer = AIOKafkaConsumer(
            self.place_changes_topic,
            bootstrap_servers=self.bootstrap_servers,
            group_id="travelmate-place-indexer-v1",
            enable_auto_commit=False,
            auto_offset_reset="earliest",
            value_deserializer=lambda value: json.loads(value.decode("utf-8")),
            max_poll_interval_ms=600_000,
        )
        self.request_consumer = AIOKafkaConsumer(
            self.request_topic,
            bootstrap_servers=self.bootstrap_servers,
            group_id="travelmate-recommendation-worker-v1",
            enable_auto_commit=False,
            auto_offset_reset="earliest",
            value_deserializer=lambda value: json.loads(value.decode("utf-8")),
            max_poll_interval_ms=600_000,
        )
        self.tasks: list[asyncio.Task[None]] = []

    async def start(self) -> None:
        await self.producer.start()
        await self.place_consumer.start()
        await self.request_consumer.start()
        self.tasks = [
            asyncio.create_task(self._consume_place_changes(), name="place-change-consumer"),
            asyncio.create_task(self._consume_recommendation_requests(), name="recommendation-consumer"),
            asyncio.create_task(self._process_place_jobs(), name="place-index-worker"),
            asyncio.create_task(self._process_recommendation_jobs(), name="recommendation-worker"),
            asyncio.create_task(self._publish_result_outbox(), name="recommendation-result-relay"),
        ]

    async def stop(self) -> None:
        for task in self.tasks:
            task.cancel()
        await asyncio.gather(*self.tasks, return_exceptions=True)
        await self.request_consumer.stop()
        await self.place_consumer.stop()
        await self.producer.stop()

    async def _consume_place_changes(self) -> None:
        async for message in self.place_consumer:
            try:
                await self._accept_place_event(message.value)
                await self.place_consumer.commit()
            except Exception:
                LOGGER.exception("Failed to persist place change event")
                await asyncio.sleep(1)

    async def _accept_place_event(self, event: dict[str, Any]) -> None:
        event_id = uuid.UUID(event["event_id"])
        place_id = int(event["place_id"])
        source_version = int(event["source_version"])
        event_type = PlaceEventType(event["event_type"])
        source = event.get("source") or {}
        payload = json.dumps(event, ensure_ascii=False, allow_nan=False)

        async with self.database_pool.acquire() as connection:
            async with connection.transaction():
                await connection.execute(
                    """
                    INSERT INTO place_index_jobs
                        (job_id, event_id, place_id, source_version, payload)
                    VALUES ($1, $2, $3, $4, $5::jsonb)
                    ON CONFLICT (event_id) DO NOTHING
                    """,
                    uuid.uuid4(),
                    event_id,
                    place_id,
                    source_version,
                    payload,
                )
                if event_type == PlaceEventType.DELETED:
                    await connection.execute(
                        """
                        INSERT INTO place_embeddings
                            (place_id, source_version, latest_seen_version, name, embedding, document_status)
                        VALUES ($1, $2, $2, '[deleted]', NULL, 'DELETED')
                        ON CONFLICT (place_id) DO UPDATE SET
                            latest_seen_version = EXCLUDED.latest_seen_version,
                            source_version = EXCLUDED.source_version,
                            name = '[deleted]', description = NULL, embedding = NULL,
                            search_description = NULL, enrichment_snapshot_id = NULL,
                            document_status = 'DELETED', indexed_at = now()
                        WHERE place_embeddings.latest_seen_version <= EXCLUDED.latest_seen_version
                        """,
                        place_id,
                        source_version,
                    )
                else:
                    await connection.execute(
                        """
                        INSERT INTO place_embeddings
                            (place_id, source_version, latest_seen_version, name, description,
                             region, city, category, source_category, latitude, longitude,
                             tour_content_id, image_url, homepage_url, legal_district_code, embedding, document_status)
                        VALUES ($1, $2, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14, NULL, 'READY')
                        ON CONFLICT (place_id) DO UPDATE SET
                            latest_seen_version = GREATEST(place_embeddings.latest_seen_version, EXCLUDED.latest_seen_version)
                        """,
                        place_id,
                        source_version,
                        source["name"],
                        source.get("description"),
                        source.get("region"),
                        source.get("city"),
                        source.get("category"),
                        source.get("source_category"),
                        source.get("latitude"),
                        source.get("longitude"),
                        source.get("tour_content_id"),
                        source.get("image_url"),
                        source.get("homepage_url"),
                        source.get("legal_district_code"),
                    )

    async def _consume_recommendation_requests(self) -> None:
        async for message in self.request_consumer:
            try:
                await self._accept_recommendation_request(message.value)
                await self.request_consumer.commit()
            except Exception:
                LOGGER.exception("Failed to persist recommendation request")
                await asyncio.sleep(1)

    async def _accept_recommendation_request(self, event: dict[str, Any]) -> None:
        if event.get("schema_version") != 1 or event.get("event_type") != "RECOMMENDATION_REQUESTED":
            raise ValueError("Unsupported recommendation event")
        if not isinstance(event.get("query"), str) or not event["query"].strip():
            raise ValueError("Recommendation query must not be empty")
        if not 1 <= int(event.get("limit", 0)) <= MAX_RECOMMENDATION_LIMIT:
            raise ValueError("Recommendation limit is outside the supported range")
        request_id = uuid.UUID(event["request_id"])
        event_id = uuid.UUID(event["event_id"])
        context_version = int(event["context_version"])
        payload = json.dumps(event, ensure_ascii=False, allow_nan=False)
        async with self.database_pool.acquire() as connection:
            await connection.execute(
                """
                INSERT INTO recommendation_requests
                    (request_id, event_id, context_version, payload)
                VALUES ($1, $2, $3, $4::jsonb)
                ON CONFLICT (request_id) DO NOTHING
                """,
                request_id,
                event_id,
                context_version,
                payload,
            )

    async def _process_place_jobs(self) -> None:
        while True:
            job = await self._claim_job("place_index_jobs")
            if job is None:
                await asyncio.sleep(0.5)
                continue
            try:
                await self._index_place_job(job)
            except Exception:
                LOGGER.exception("Place indexing job failed: %s", job["job_id"])
                await self._finish_place_job(job["job_id"], "FAILED", "INDEXING_FAILED")

    async def _index_place_job(self, job: Any) -> None:
        payload = json.loads(job["payload"])
        event_type = PlaceEventType(payload["event_type"])
        source = payload.get("source") or {}
        if event_type == PlaceEventType.DELETED:
            await self._finish_place_job(job["job_id"], "SUCCEEDED", None)
            return

        current_version = await self.database_pool.fetchval(
            "SELECT latest_seen_version FROM place_embeddings WHERE place_id = $1",
            job["place_id"],
        )
        if current_version != job["source_version"]:
            await self._finish_place_job(job["job_id"], "SUPERSEDED", None)
            return

        place = ExistingPlace.from_mapping({**source, "place_id": job["place_id"]})
        enrichment = await latest_snapshot(self.database_pool, place)
        chunk_generation, imported_chunks = await desired_chunks(self.database_pool, place)
        excerpt_chunks = await reviewed_excerpt_chunks(self.database_pool, place)
        all_chunks = imported_chunks + tourapi_chunks(place) + excerpt_chunks
        active_chunks = select_active(
            place.place_id,
            all_chunks,
            self.active_selection,
        )
        archive_root = Path(os.environ.get("LOCATION_REVIEW_DIR", "LocationReview"))
        await to_thread.run_sync(lambda: archive_index_input(archive_root, place, all_chunks))
        with tracer().start_as_current_span("embedding.model_inference") as span:
            span.set_attribute("embedding.device", embedder.device)
            texts, primary_index = index_embedding_inputs(place, active_chunks)
            base_text_count = len(texts)
            relation_inputs = relation_embedding_inputs(active_chunks) if getattr(self, "use_relation_vectors", False) is True else []
            texts += [entry.text for entry in relation_inputs]
            span.set_attribute("embedding.relation_text_count", len(relation_inputs))
            span.set_attribute("embedding.text_count", len(texts))
            span.set_attribute("embedding.active_chunk_count", len(active_chunks))
            span.set_attribute("embedding.active_chunks_below_target", len(active_chunks) < MIN_TARGET_ACTIVE_CHUNKS)
            vectors = await to_thread.run_sync(lambda: embedder.embed(texts))
            vector = vectors[primary_index]
            chunk_vectors = vectors[:len(active_chunks)]
        vector_text = "[" + ",".join(map(str, vector)) + "]"
        async with self.database_pool.acquire() as connection:
            async with connection.transaction():
                updated = await connection.execute(
                    """
                    UPDATE place_embeddings
                    SET source_version = $2, name = $3, description = $4, region = $5,
                        city = $6, category = $7, source_category = $8, latitude = $9,
                        longitude = $10, tour_content_id = $11, image_url = $12,
                        homepage_url = $13, embedding = $14::vector,
                        document_status = 'READY', indexed_at = now(),
                        search_description = NULL, enrichment_snapshot_id = $15,
                        index_config_version = 'bge-m3-contextual-v1',
                        -- 코드가 없던 때 만들어진 이벤트가 늦게 와도 채워 둔 코드를 지우지 않는다.
                        legal_district_code = COALESCE($18, legal_district_code)
                    WHERE place_id = $1 AND latest_seen_version = $2 AND chunk_generation = $17
                      AND (SELECT snapshot_id FROM place_enrichment_snapshots
                           WHERE place_id = $1 AND source_fingerprint = $16
                           ORDER BY collected_at DESC, snapshot_id DESC LIMIT 1)
                          IS NOT DISTINCT FROM $15::uuid
                    """,
                    job["place_id"],
                    job["source_version"],
                    source["name"],
                    source.get("description"),
                    source.get("region"),
                    source.get("city"),
                    source.get("category"),
                    source.get("source_category"),
                    source.get("latitude"),
                    source.get("longitude"),
                    source.get("tour_content_id"),
                    source.get("image_url"),
                    source.get("homepage_url"),
                    vector_text,
                    enrichment["snapshot_id"] if enrichment else None,
                    place.source_fingerprint,
                    chunk_generation,
                    source.get("legal_district_code"),
                )
                status = "SUCCEEDED" if updated == "UPDATE 1" else "SUPERSEDED"
                if status == "SUCCEEDED":
                    await preserve_chunks(connection, all_chunks)
                    await activate_chunks(connection, place.place_id, active_chunks, chunk_vectors)
                    if relation_inputs:
                        await store_relation_embeddings(connection, relation_inputs, vectors[base_text_count:])
                await connection.execute(
                    "UPDATE place_index_jobs SET status = $2, updated_at = now() WHERE job_id = $1",
                    job["job_id"],
                    status,
                )

    async def _process_recommendation_jobs(self) -> None:
        while True:
            request = await self._claim_job("recommendation_requests")
            if request is None:
                await asyncio.sleep(0.25)
                continue
            try:
                await self._complete_recommendation(request)
            except Exception:
                LOGGER.exception("Recommendation job failed: %s", request["request_id"])
                await self._save_recommendation_result(request, self._failed_result(request))

    async def _complete_recommendation(self, request: Any) -> None:
        payload = json.loads(request["payload"])
        request_created_at = request["created_at"]
        requested_at = datetime.fromisoformat(payload["requested_at"].replace("Z", "+00:00"))
        queue_elapsed_ms = max(0.0, (datetime.now(UTC) - request_created_at).total_seconds() * 1000)
        kafka_to_database_ms = max(0.0, (request_created_at - requested_at).total_seconds() * 1000)

        with tracer().start_as_current_span(
            "recommendation.worker_queue",
            context=trace_parent(payload),
            start_time=int(request_created_at.timestamp() * 1_000_000_000),
        ) as queue_span:
            queue_span.set_attribute("search.query", payload["query"])
            queue_span.set_attribute("search.ranking_mode", payload["ranking_mode"])
            queue_span.set_attribute("recommendation.worker_queue.elapsed_ms", queue_elapsed_ms)
            queue_span.set_attribute("recommendation.kafka_to_database_ms", kafka_to_database_ms)

        result = await self.recommend(payload, str(request["request_id"]), request["context_version"])
        await self._save_recommendation_result(request, result)

    async def _save_recommendation_result(self, request: Any, result: dict[str, Any]) -> None:
        result_event_id = uuid.UUID(result["event_id"])
        serialized_result = json.dumps(result, ensure_ascii=False, allow_nan=False)
        async with self.database_pool.acquire() as connection:
            async with connection.transaction():
                await connection.execute(
                    """
                    UPDATE recommendation_requests
                    SET status = $2, result_payload = $3::jsonb, updated_at = now()
                    WHERE request_id = $1 AND status = 'RUNNING'
                    """,
                    request["request_id"],
                    result["status"],
                    serialized_result,
                )
                await connection.execute(
                    """
                    INSERT INTO recommendation_result_outbox (event_id, request_id, payload)
                    VALUES ($1, $2, $3::jsonb)
                    ON CONFLICT (request_id) DO NOTHING
                    """,
                    result_event_id,
                    request["request_id"],
                    serialized_result,
                )

    def _failed_result(self, request: Any) -> dict[str, Any]:
        payload = json.loads(request["payload"])
        return {
            "schema_version": 1,
            "event_id": str(uuid.uuid4()),
            "event_type": "RECOMMENDATION_FAILED",
            "request_id": str(request["request_id"]),
            "context_version": request["context_version"],
            "status": "FAILED",
            "error_code": "RECOMMENDATION_FAILED",
            "failed_stage": "PROCESSING",
            "retryable": True,
            "query": payload["query"],
            "completed_at": datetime.now(UTC).isoformat(),
            "items": [],
        }

    async def _publish_result_outbox(self) -> None:
        while True:
            async with self.database_pool.acquire() as connection:
                events = await connection.fetch(
                    """
                    SELECT event_id, request_id, payload::text AS payload
                    FROM recommendation_result_outbox
                    WHERE published_at IS NULL
                    ORDER BY created_at
                    LIMIT 50
                    """
                )
            for event in events:
                payload = json.loads(event["payload"])
                try:
                    await self.producer.send_and_wait(
                        self.result_topic,
                        payload,
                        key=str(event["request_id"]).encode("utf-8"),
                    )
                    await self.database_pool.execute(
                        "UPDATE recommendation_result_outbox SET published_at = now() WHERE event_id = $1",
                        event["event_id"],
                    )
                except Exception:
                    LOGGER.exception("Recommendation result publish failed: %s", event["event_id"])
                    break
            await asyncio.sleep(0.5)

    async def _claim_job(self, table: str) -> Any | None:
        if table not in {"place_index_jobs", "recommendation_requests"}:
            raise ValueError("Unsupported job table")
        key_column = "job_id" if table == "place_index_jobs" else "request_id"
        async with self.database_pool.acquire() as connection:
            async with connection.transaction():
                return await connection.fetchrow(
                    f"""
                    WITH next_job AS (
                        SELECT {key_column} FROM {table}
                        WHERE status = 'PENDING'
                        ORDER BY created_at
                        FOR UPDATE SKIP LOCKED
                        LIMIT 1
                    )
                    UPDATE {table} AS job
                    SET status = 'RUNNING', attempt_count = attempt_count + 1, updated_at = now()
                    FROM next_job
                    WHERE job.{key_column} = next_job.{key_column}
                    RETURNING job.*
                    """
                )

    async def _finish_place_job(self, job_id: uuid.UUID, status: str, error_code: str | None) -> None:
        await self.database_pool.execute(
            """
            UPDATE place_index_jobs SET status = $2, last_error_code = $3, updated_at = now()
            WHERE job_id = $1
            """,
            job_id,
            status,
            error_code,
        )
