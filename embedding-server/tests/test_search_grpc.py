"""실제 gRPC 서버를 띄워 요청·응답 변환과 오류 상태를 확인한다. 검색은 가짜로 바꿔 모델을 싣지 않는다."""
from __future__ import annotations

from contextlib import nullcontext
import json
from pathlib import Path
import sys
import tempfile
from typing import Any
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT)]
import grpc

from app.grpc_server import request_payload, start_grpc_server
from app.search_grpc import recommendation_pb2 as pb
from app.search_grpc import recommendation_pb2_grpc as pb_grpc

EVIDENCE = [{"chunk_text": "벤치가 많은 공원이다.", "place_refs": [{"place_id": 7, "role": "subject"}]}]


class FakeSearch:
    def __init__(self, outcome: dict[str, Any] | Exception) -> None:
        self.outcome = outcome
        self.calls: list[tuple[dict[str, Any], str, int]] = []

    async def recommend(self, payload: dict[str, Any], request_id: str, context_version: int) -> dict[str, Any]:
        self.calls.append((payload, request_id, context_version))
        if isinstance(self.outcome, Exception):
            raise self.outcome
        return self.outcome

    async def place_texts(self, place_ids: list[int]) -> dict[int, list[str]]:
        return {place_id: ["설명", "후기"] for place_id in place_ids if place_id != 9}

    async def place_reviews(self, query: str, place_ids: list[int], limit_per_place: int) -> dict[int, list[dict[str, Any]]]:
        return {place_id: EVIDENCE[:limit_per_place] for place_id in place_ids if place_id != 9}


def completed(*items: dict[str, Any]) -> dict[str, Any]:
    return {"items": list(items), "candidate_count": 12, "rerank_status": "APPLIED"}


class SearchGrpcTests(unittest.IsolatedAsyncioTestCase):
    def test_optional_spoken_query_survives_wire_encoding_only_when_present(self) -> None:
        request = pb.RecommendRequest(query="나무 그늘", ranking_mode=pb.RERANKED, limit=5)
        self.assertNotIn("spoken_query", request_payload(request))
        request.spoken_query = "나무 그늘에 앉아 쉴 곳"
        decoded = pb.RecommendRequest.FromString(request.SerializeToString())
        self.assertEqual(request_payload(decoded)["spoken_query"], request.spoken_query)
        self.assertEqual(decoded.DESCRIPTOR.fields_by_name["spoken_query"].number, 8)

    async def call(self, search: FakeSearch, request: pb.RecommendRequest) -> pb.RecommendResponse:
        server, port = await start_grpc_server(search, "127.0.0.1:0")
        self.addAsyncCleanup(server.stop, None)
        async with grpc.aio.insecure_channel(f"127.0.0.1:{port}") as channel:
            return await pb_grpc.RecommendationSearchStub(channel).Recommend(request, timeout=10)

    async def test_request_becomes_the_kafka_payload_shape_and_result_keeps_absent_fields_absent(self) -> None:
        search = FakeSearch(completed({
            "place_id": 7, "rank": 1, "name": "서울로7017", "description": None, "region": "서울", "city": "중구",
            "category": "공원", "source_category": None, "latitude": 37.556, "longitude": 126.969,
            "tour_content_id": 12345, "image_url": None, "homepage_url": None,
            "semantic_score": 0.81, "rerank_score": None, "evidence_chunks": EVIDENCE,
        }))
        request = pb.RecommendRequest(
            request_id="req-1", query="서울역 근처 쉬기 좋은 공원", ranking_mode=pb.RERANKED, limit=5,
            traceparent="00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01",
            filters=pb.Filters(region="서울", exclude_place_ids=[3, 4], legal_district_codes=["11110"], area=pb.Area(
                type=pb.CIRCLE, center=pb.Coordinate(lat=37.5547, lon=126.9707), radius_meters=1500)),
        )

        response = await self.call(search, request)

        payload, request_id, context_version = search.calls[0]
        self.assertEqual((request_id, context_version), ("req-1", 0))
        self.assertEqual(payload, {
            "query": "서울역 근처 쉬기 좋은 공원", "ranking_mode": "RERANKED", "limit": 5,
            "filters": {"region": "서울", "city": None, "category": None, "exclude_place_ids": [3, 4], "legal_district_codes": ["11110"],
                        "area": {"type": "CIRCLE", "center": {"lat": 37.5547, "lon": 126.9707}, "radius_meters": 1500}},
            "traceparent": "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01", "tracestate": None,
        })
        item = response.items[0]
        self.assertEqual((response.candidate_count, response.rerank_status), (12, "APPLIED"))
        self.assertEqual((item.place_id, item.rank, item.name, item.tour_content_id), (7, 1, "서울로7017", "12345"))
        self.assertFalse(item.HasField("description"))
        self.assertFalse(item.HasField("rerank_score"))
        self.assertAlmostEqual(item.latitude, 37.556)
        self.assertEqual(json.loads(item.evidence_chunks_json), EVIDENCE)

    async def test_invalid_request_is_invalid_argument_and_other_failures_hide_their_detail(self) -> None:
        request = pb.RecommendRequest(request_id="req-2", query="공원", ranking_mode=pb.SEMANTIC_ONLY, limit=5)
        cases = [
            (ValueError("Recommendation limit is outside the supported range"), grpc.StatusCode.INVALID_ARGUMENT,
             "Recommendation limit is outside the supported range"),
            (RuntimeError("password=secret in connection string"), grpc.StatusCode.INTERNAL, "Recommendation failed"),
        ]
        for failure, status, detail in cases:
            with self.subTest(status=status), self.assertLogs("app.grpc_server", "ERROR") if status == grpc.StatusCode.INTERNAL else nullcontext():
                with self.assertRaises(grpc.aio.AioRpcError) as raised:
                    await self.call(FakeSearch(failure), request)
                self.assertEqual((raised.exception.code(), raised.exception.details()), (status, detail))

    async def test_place_texts_come_back_by_place_and_unknown_places_are_left_out(self) -> None:
        server, port = await start_grpc_server(FakeSearch({}), "127.0.0.1:0")
        self.addAsyncCleanup(server.stop, None)
        async with grpc.aio.insecure_channel(f"127.0.0.1:{port}") as channel:
            response = await pb_grpc.RecommendationSearchStub(channel).GetPlaceTexts(pb.PlaceTextsRequest(place_ids=[7, 9]), timeout=10)
        self.assertEqual([(place.place_id, list(place.texts)) for place in response.places], [(7, ["설명", "후기"])])

    async def test_place_reviews_come_back_by_place_and_a_missing_limit_is_refused(self) -> None:
        server, port = await start_grpc_server(FakeSearch({}), "127.0.0.1:0")
        self.addAsyncCleanup(server.stop, None)
        async with grpc.aio.insecure_channel(f"127.0.0.1:{port}") as channel:
            stub = pb_grpc.RecommendationSearchStub(channel)
            response = await stub.GetPlaceReviews(pb.PlaceReviewsRequest(query="공원", place_ids=[7, 9], limit_per_place=10), timeout=10)
            self.assertEqual([(place.place_id, json.loads(place.evidence_chunks_json)) for place in response.places], [(7, EVIDENCE)])
            with self.assertRaises(grpc.aio.AioRpcError) as raised:
                await stub.GetPlaceReviews(pb.PlaceReviewsRequest(query="공원", place_ids=[7]), timeout=10)
            self.assertEqual(raised.exception.code(), grpc.StatusCode.INVALID_ARGUMENT)

    def test_generated_code_matches_the_shared_proto(self) -> None:
        try:
            sys.path.insert(0, str(ROOT / "scripts"))
            from generate_search_grpc import generate
        except ImportError:
            self.skipTest("grpcio-tools가 없어 생성 코드를 비교하지 못했다")
        with tempfile.TemporaryDirectory() as output:
            generate(Path(output))
            for name in ("recommendation_pb2.py", "recommendation_pb2_grpc.py"):
                fresh = (Path(output) / "app/search_grpc" / name).read_text(encoding="utf-8")
                committed = (ROOT / "app/search_grpc" / name).read_text(encoding="utf-8")
                self.assertEqual(committed, fresh, f"{name}이 proto와 다르다. scripts/generate_search_grpc.py를 다시 실행할 것")


if __name__ == "__main__":
    unittest.main()
