"""일반·복합 질문이 이동 전용 정책으로 보류되거나 덮어써지지 않는지 검사한다."""
from __future__ import annotations

import ast
from copy import deepcopy
from datetime import UTC, datetime
from enum import StrEnum
from itertools import zip_longest
import json
from pathlib import Path
import sys
import time
from types import MethodType, SimpleNamespace
from typing import Any, Callable
import unittest
from unittest.mock import AsyncMock, MagicMock
import uuid

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT), str(ROOT / "tests")]
from app.contextual.contracts import ContentKind
from app.contextual.observation_search import ObservationFilter
from app.contextual.ranking import EvidenceCount, one_per_linked_place
from app.contextual.candidate_selection import MAX_REVIEW_CANDIDATES, CandidateMode, resolve_candidate_selection
from app.contextual.rerank_input import RerankInputMode, resolve_rerank_input
from app.contextual.retrieval import resolve_retrieval_strategy
from app.contextual.result_mapping import result_item
from app.contextual.relations import RelationImportance
from contextual_search_fixtures import BLOCK, WALK, candidate, document
from test_rerank_input import RERANKER, row


async def inline(function: Callable[[], Any]) -> Any:
    return function()


def runtime_for(
    candidates: list[dict[str, Any]],
    scores: list[float],
    *,
    count: EvidenceCount = EvidenceCount.ONE,
) -> tuple[Any, MagicMock]:
    # Kafka 작업자의 큐 처리와 전달 방식과 무관한 검색 본체를 함께 실행한다.
    worker = ast.parse((ROOT / "app/kafka_runtime.py").read_text(encoding="utf-8"))
    search = ast.parse((ROOT / "app/recommendation_search.py").read_text(encoding="utf-8"))
    wanted = {
        "KafkaRuntime": ("_complete_recommendation",),
        "RecommendationSearch": ("recommend", "_rank_query", "_retrieve_candidates", "_eligible_place_ids", "_to_result_item"),
    }
    methods = [deepcopy(node) for syntax in (worker, search) for runtime_class in syntax.body
               if isinstance(runtime_class, ast.ClassDef) and runtime_class.name in wanted
               for node in runtime_class.body if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))
               and node.name in wanted[runtime_class.name]]
    for method in methods:
        method.decorator_list = []
    enums = [deepcopy(node) for node in search.body
             if (isinstance(node, ast.ClassDef) and node.name == "RankingMode")
             or (isinstance(node, ast.FunctionDef) and node.name in ("trace_parent", "_traceable_filters"))
             or (isinstance(node, ast.Assign) and node.targets[0].id == "MAX_RECOMMENDATION_LIMIT")]
    model = MagicMock(device="mock-only", model_name="mock-only", batch_size=8, execution_mode="mock-only")
    model.rerank.return_value = scores
    model.input_token_lengths.side_effect = lambda query, texts: [10] * len(texts)
    embedder = MagicMock(device="mock-only")
    embedder.embed.return_value = [[1.0] + [0.0] * 1023]
    embedder.getDimension.return_value = 1024
    namespace = {"PlaceMetadataFilter": __import__("app.contextual.metadata_filter", fromlist=["PlaceMetadataFilter"]).PlaceMetadataFilter,
        "Any": Any, "StrEnum": StrEnum, "json": json, "time": time, "uuid": uuid, "datetime": datetime, "UTC": UTC,
        "EvidenceCount": EvidenceCount, "one_per_linked_place": one_per_linked_place, "ObservationFilter": ObservationFilter,
        "zip_longest": zip_longest,
        "resolve_retrieval_strategy": resolve_retrieval_strategy,
        "RerankInputMode": RerankInputMode, "resolve_rerank_input": resolve_rerank_input,
        "CandidateMode": CandidateMode, "resolve_candidate_selection": resolve_candidate_selection,
        "MAX_REVIEW_CANDIDATES": MAX_REVIEW_CANDIDATES, "RETRIEVE_TOP_K": 30, "TraceContextTextMapPropagator": MagicMock(), "tracer": MagicMock(),
        "embedder": embedder, "reranker": model, "to_thread": SimpleNamespace(run_sync=inline), "result_item": result_item,
    }
    exec(compile(ast.Module(body=[*enums, *methods], type_ignores=[]), "<general-search-contract>", "exec"), namespace)
    records = []
    candidates = deepcopy(candidates)
    for entry in candidates:
        documents = entry.pop("reranked_evidence_chunks", [])
        records.extend({"place_id": entry["place_id"], "source_version": entry["source_version"],
                        "evidence": evidence, "semantic_score": evidence["semantic_score"]} for evidence in documents)
        for key in ("region", "city", "category", "source_category", "latitude", "longitude", "tour_content_id", "image_url", "homepage_url"):
            entry[key] = None
        entry.setdefault("parent_place_id", None)
        entry.update(name="검사 공원", latest_seen_version=entry["source_version"])
    runtime = SimpleNamespace(
        evidence_count=count,
        _retrieve_candidates=AsyncMock(return_value=candidates),
        _eligible_place_ids=AsyncMock(return_value=[row["place_id"] for row in candidates]),
        _retrieve_evidence=AsyncMock(return_value=records),
        _retrieve_quality_context=AsyncMock(side_effect=AssertionError("일반 검색은 실험용 이동 정책을 조회하지 않는다")),
        _save_recommendation_result=AsyncMock(),
        _to_result_item=namespace["_to_result_item"],
    )
    runtime._complete_recommendation = MethodType(namespace["_complete_recommendation"], runtime)
    runtime.recommend = MethodType(namespace["recommend"], runtime)
    runtime._rank_query = MethodType(namespace["_rank_query"], runtime)
    runtime._retrieve_with_filters = MethodType(namespace["_retrieve_candidates"], runtime)
    runtime._filter_places = MethodType(namespace["_eligible_place_ids"], runtime)
    return runtime, model


def request_for(
    query: str,
    *,
    semantic_only: bool = False,
    limit: int = 20,
    filters: dict[str, Any] | None = None,
) -> dict[str, Any]:
    now = datetime.now(UTC)
    return {"request_id": uuid.uuid4(), "created_at": now, "context_version": 1, "payload": json.dumps({
        "query": query, "ranking_mode": "SEMANTIC_ONLY" if semantic_only else "RERANKED",
        "requested_at": now.isoformat(), "limit": limit, "filters": filters or {},
    })}


class GeneralSearchContractTests(unittest.IsolatedAsyncioTestCase):
    async def test_review_is_selected_using_the_vector_that_won_each_place(self) -> None:
        places = [candidate(place_id, [document("작은 숲이다.", relation=False)], [.8]) for place_id in (1, 2)]
        runtime, model = runtime_for(places, [])
        runtime.rerank_input_mode = RerankInputMode.BASE_AND_REVIEW
        model.model = RERANKER.model
        model.rerank.side_effect = [[.9, .5], [.5, .9]]
        embedder = runtime.recommend.__func__.__globals__["embedder"]
        embedder.embed.side_effect = [[[1.0]], [[2.0]]]
        reviews = {"[1.0]": "나무 아래에서 쉬었다.", "[2.0]": "잎 사이로 바람 소리가 들렸다."}

        async def nearest(candidates: list[dict[str, Any]], vector: str) -> list[dict[str, Any]]:
            return [
                {**row(entry["place_id"], review=document(reviews[vector], relation=False)),
                 "source_version": entry["source_version"]}
                for entry in candidates
            ]

        runtime._retrieve_base_and_review = AsyncMock(side_effect=nearest)
        payload = json.loads(request_for("숲")["payload"])
        payload["spoken_query"] = "바람 소리를 들을 수 있는 숲"
        result = await runtime.recommend(payload, "request", 1)
        self.assertEqual([item["place_id"] for item in result["items"]], [1, 2])
        self.assertEqual([item["evidence_chunks"][0]["chunk_text"] for item in result["items"]], list(reviews.values()))

    async def test_both_queries_use_the_same_region_exclusions_and_eligible_ids(self) -> None:
        runtime, _ = runtime_for([], [])
        connection = SimpleNamespace(fetch=AsyncMock(side_effect=[[{"place_id": 3}], [], []]))
        runtime.database_pool = MagicMock()
        runtime.database_pool.acquire.return_value.__aenter__ = AsyncMock(return_value=connection)
        runtime._eligible_place_ids = runtime._filter_places
        runtime._retrieve_candidates = runtime._retrieve_with_filters
        runtime._attach_original_fields = AsyncMock(return_value=[])
        filters = {"region": "가람시", "city": "달빛구", "exclude_place_ids": [7]}
        payload = json.loads(request_for("공원", filters=filters)["payload"])
        payload["spoken_query"] = "바람이 시원한 공원"
        result = await runtime.recommend(payload, "request", 1)
        self.assertEqual(result["items"], [])
        eligible, routed, spoken = connection.fetch.await_args_list
        self.assertEqual(eligible.args[1:], ("가람시", "달빛구", [7]))
        for lookup in (routed, spoken):
            sql, _, *parameters = lookup.args
            self.assertIn("region = $2", sql)
            self.assertIn("city = $3", sql)
            self.assertIn("NOT (place_id = ANY($4::bigint[])", sql)
            self.assertIn("place_id = ANY($5::bigint[])", sql)
            self.assertEqual(parameters[:4], ["가람시", "달빛구", [7], [3]])

    async def test_absent_blank_or_equal_spoken_query_keeps_the_single_search(self) -> None:
        query = "그늘이 있는 공원"
        places = [candidate(1, [document("큰 나무 그늘에 앉아 쉬었다.", relation=False)], [0.7])]
        baseline = None
        for spoken in (None, "", "  ", query, f" {query} "):
            runtime, model = runtime_for(places, [0.7])
            payload = json.loads(request_for(query)["payload"])
            if spoken is not None:
                payload["spoken_query"] = spoken
            result = await runtime.recommend(payload, "request", 1)
            runtime._retrieve_candidates.assert_awaited_once()
            model.rerank.assert_called_once()
            stable = {key: value for key, value in result.items() if key not in ("event_id", "completed_at")}
            if baseline is None:
                baseline = stable
            self.assertEqual(stable, baseline)

    async def test_interleaving_keeps_first_evidence_and_skips_linked_places_before_limiting(self) -> None:
        def place(place_id: int, quote: str, parent: int | None = None) -> dict[str, Any]:
            return {**candidate(place_id, [document(quote, relation=False)], [0.7]), "parent_place_id": parent}

        routed = [place(1, "첫 나무 아래에서 쉬었다."), place(2, "연못이 보였다."), place(3, "단풍이 보였다."), place(4, "새가 울었다.")]
        spoken = [place(5, "작은 벤치에 앉았다."), place(1, "다른 나무 아래에서 쉬었다."), place(6, "연못 옆 정원이었다.", 2), place(7, "바람이 불었다.")]
        runtime, model = runtime_for(routed + spoken, [])
        rows = runtime._retrieve_candidates.return_value
        runtime._retrieve_candidates.side_effect = [rows[:len(routed)], rows[len(routed):]]
        model.rerank.side_effect = [[.9, .8, .7, .6], [.9, .8, .7, .6]]
        filters = {"region": "가람시", "exclude_place_ids": [8]}
        payload = json.loads(request_for("나무 그늘", limit=5, filters=filters)["payload"])
        payload["spoken_query"] = "나무 아래 벤치에 앉고 싶어"
        result = await runtime.recommend(payload, "request", 1)
        self.assertEqual([item["place_id"] for item in result["items"]], [1, 5, 2, 3, 4])
        self.assertEqual([item["rank"] for item in result["items"]], [1, 2, 3, 4, 5])
        self.assertEqual(result["items"][0]["evidence_chunks"][0]["chunk_text"], "첫 나무 아래에서 쉬었다.")
        self.assertEqual(result["items"][1]["evidence_chunks"][0]["chunk_text"], "작은 벤치에 앉았다.")
        runtime._eligible_place_ids.assert_awaited_once()
        calls = runtime._retrieve_candidates.await_args_list
        self.assertEqual([call.args[0]["filters"] for call in calls], [filters, filters])
        self.assertIs(calls[0].args[0]["eligible_place_ids"], calls[1].args[0]["eligible_place_ids"])
        self.assertEqual([call.args[0] for call in model.rerank.call_args_list], [payload["query"], payload["spoken_query"]])

    async def test_either_empty_ranking_uses_the_other_in_full(self) -> None:
        places = [candidate(1, [document("물소리가 들렸다.", relation=False)], [.7])]
        for empty_first in (True, False):
            runtime, model = runtime_for(places, [.7])
            rows = runtime._retrieve_candidates.return_value
            runtime._retrieve_candidates.side_effect = [[], rows] if empty_first else [rows, []]
            payload = json.loads(request_for("작은 연못")["payload"])
            payload["spoken_query"] = "물소리가 들리는 곳"
            result = await runtime.recommend(payload, "request", 1)
            self.assertEqual([item["place_id"] for item in result["items"]], [1])
            self.assertEqual(result["rerank_status"], "APPLIED")
            model.rerank.assert_called_once()

    async def test_final_places_never_include_linked_parent_and_child_places(self) -> None:
        palace, greenhouse, main_hall, other_palace, park = 378, 1416, 1417, 1411, 901
        parents = {greenhouse: palace, main_hall: palace}

        async def final_places(order: list[int], semantic_only: bool, limit: int = 3) -> list[tuple[int, int]]:
            scores = [1 - index / 10 for index in range(len(order))]
            places = [{**candidate(place_id, [document("궁궐이다.", relation=False)], [score]), "parent_place_id": parents.get(place_id)}
                      for place_id, score in zip(order, scores, strict=True)]
            runtime, _ = runtime_for(places, scores)
            await runtime._complete_recommendation(request_for("궁궐을 보고 싶어", semantic_only=semantic_only, limit=limit))
            return [(item["rank"], item["place_id"]) for item in runtime._save_recommendation_result.await_args.args[1]["items"]]
        for semantic_only in (False, True):
            with self.subTest(semantic_only=semantic_only):
                self.assertEqual(await final_places([palace, greenhouse, main_hall, other_palace, park], semantic_only),
                                 [(1, palace), (2, other_palace), (3, park)])
                # 하위 장소의 순위가 더 높으면 그 하위 장소를 남긴다. 하위끼리도 함께 나오지 않는다.
                self.assertEqual(await final_places([main_hall, greenhouse, other_palace, palace, park], semantic_only),
                                 [(1, main_hall), (2, other_palace), (3, park)])
                self.assertEqual(await final_places([greenhouse, palace], semantic_only), [(1, greenhouse)])

    async def test_wifi_connection_is_not_withheld_in_either_ranking_mode(self) -> None:
        wifi = document("와이파이 연결이 안정적이고 콘센트가 있다.", relation=False, kind=ContentKind.FACILITY)
        for semantic_only in (False, True):
            for query in ("와이파이 연결이 잘되는 곳", "인터넷 연결 가능한 곳"):
                with self.subTest(query=query, semantic_only=semantic_only):
                    runtime, model = runtime_for([candidate(901, [wifi], [0.8])], [0.8])
                    await runtime._complete_recommendation(request_for(query, semantic_only=semantic_only))
                    result = runtime._save_recommendation_result.await_args.args[1]
                    self.assertEqual(result["returned_count"], 1)
                    self.assertEqual(result["items"][0]["description"], wifi["chunk_text"])
                    self.assertEqual(result["items"][0]["evidence_assessment"], {"status": "not_assessed"})
                    self.assertNotIn("withheld_results", result)
                    self.assertEqual(result["warnings"], [])
                    runtime._retrieve_quality_context.assert_not_called()
                    runtime._retrieve_evidence.assert_not_called()
                    if semantic_only:
                        model.rerank.assert_not_called()

    async def test_negative_conditional_and_positive_phrases_are_never_confirmed_as_success(self) -> None:
        quotes = (
            "도착공원까지 걸어갈 수 없다.",
            "도착공원까지 걸어갈 수 있다는 말은 사실이 아니다.",
            "공사가 끝나면 도착공원까지 걸어갈 수 있다.",
            WALK,
        )
        for quote in quotes:
            with self.subTest(quote=quote):
                original = document(quote)
                runtime, _ = runtime_for([candidate(901, [original], [0.9])], [0.9])
                await runtime._complete_recommendation(request_for("주변 관광지와 연결된 곳"))
                item, = runtime._save_recommendation_result.await_args.args[1]["items"]
                self.assertEqual(item["description"], quote)
                self.assertEqual(item["evidence_assessment"], {"status": "not_assessed"})
                self.assertEqual(item["evidence_chunks"], [original])

    async def test_scenery_relation_and_blocked_record_survive_without_description_overwrite(self) -> None:
        combined = document(
            "출발공원에서 야경을 감상했다. " + WALK,
            movement_quote=WALK,
            kind=ContentKind.LANDSCAPE,
            importance=RelationImportance.SUPPORTING,
            conditions=("계단을 내려가",),
        )
        blocked = document(BLOCK, conditions=("공사로 길이 막혀",))
        query = "야경 보고 다른 관광지까지 걸어갈 수 있는 곳"
        runtime, model = runtime_for(
            [candidate(901, [combined, blocked], [0.9, 0.2])],
            [0.9, 0.2],
            count=EvidenceCount.TWO,
        )
        await runtime._complete_recommendation(request_for(query))
        item, = runtime._save_recommendation_result.await_args.args[1]["items"]
        self.assertIn("야경", item["description"])
        self.assertIn(WALK, item["description"])
        self.assertEqual(len(item["evidence_chunks"]), 2)
        for original, returned in zip((combined, blocked), item["evidence_chunks"], strict=True):
            for key in original:
                self.assertEqual(returned[key], original[key], key)
        self.assertEqual(model.rerank.call_args.args[0], query)
        self.assertIn("야경", model.rerank.call_args.args[1][0])
        self.assertIn(BLOCK, model.rerank.call_args.args[1][1])
        self.assertEqual(item["evidence_assessment"], {"status": "not_assessed"})
        runtime._retrieve_quality_context.assert_not_called()

    async def test_blocked_representative_is_not_silently_replaced_and_remains_unassessed(self) -> None:
        blocked, positive = document(BLOCK), document(WALK)
        runtime, _ = runtime_for(
            [candidate(902, [blocked, positive], [0.9, 0.1])],
            [0.9, 0.1],
            count=EvidenceCount.TWO,
        )
        await runtime._complete_recommendation(request_for("주변 관광지와 연결된 곳"))
        item, = runtime._save_recommendation_result.await_args.args[1]["items"]
        self.assertIn(BLOCK, item["description"])
        self.assertEqual(item["evidence_chunks"][0]["chunk_id"], blocked["chunk_id"])
        self.assertEqual(item["evidence_chunks"][1]["chunk_id"], positive["chunk_id"])
        self.assertEqual(item["evidence_assessment"], {"status": "not_assessed"})

    async def test_separate_scenery_and_relation_evidence_are_returned_together(self) -> None:
        scenery = document("출발공원의 야경이 아름답다.", relation=False, kind=ContentKind.LANDSCAPE)
        movement = document(WALK, conditions=("계단을 내려가",))
        runtime, _ = runtime_for(
            [candidate(901, [scenery, movement], [0.9, 0.7])],
            [0.9, 0.7],
            count=EvidenceCount.TWO,
        )
        await runtime._complete_recommendation(request_for("야경 보고 다른 관광지까지 걸어갈 수 있는 곳"))
        item, = runtime._save_recommendation_result.await_args.args[1]["items"]
        observation, relation = item["evidence_chunks"]
        self.assertIn(scenery["chunk_text"], item["description"])
        self.assertEqual(observation["content_kind"], ContentKind.LANDSCAPE)
        self.assertEqual(observation["place_refs"], scenery["place_refs"])
        self.assertEqual(relation["relations"], movement["relations"])
        self.assertEqual(relation["chunk_text"], WALK)
        self.assertEqual(item["evidence_assessment"], {"status": "not_assessed"})

    async def test_original_order_and_limit_are_preserved_without_semantic_withholding(self) -> None:
        first = document("흙길이 보인다.", relation=False)
        second = document(WALK)
        runtime, _ = runtime_for(
            [candidate(901, [first], [0.9]), candidate(902, [second], [0.01])],
            [0.9, 0.01],
        )
        await runtime._complete_recommendation(request_for("주변 관광지와 연결된 곳", limit=1))
        result = runtime._save_recommendation_result.await_args.args[1]
        self.assertEqual(result["candidate_count"], 2)
        self.assertEqual(result["returned_count"], 1)
        self.assertEqual(result["items"][0]["place_id"], 901)
        self.assertEqual(result["items"][0]["rerank_score"], 0.9)
        self.assertNotIn("withheld_count", result)

    async def test_explicit_movement_filters_are_forwarded_without_natural_language_override(self) -> None:
        original = document(WALK)
        filters = {"observation": {"content_kinds": [ContentKind.MOVEMENT], "origin_place_id": 901}}
        runtime, _ = runtime_for([candidate(901, [original], [0.3])], [0.3])
        await runtime._complete_recommendation(request_for("다른 곳으로 이동", filters=filters))
        result = runtime._save_recommendation_result.await_args.args[1]
        self.assertEqual(result["applied_filters"], filters)
        self.assertEqual(runtime._retrieve_candidates.await_args.args[0]["filters"], filters)
        self.assertEqual(result["returned_count"], 1)
        runtime._retrieve_quality_context.assert_not_called()


if __name__ == "__main__":
    unittest.main()
