"""추천 검색의 gRPC 진입점.

proto 요청을 RecommendationSearch가 받는 payload dict로 바꾸고, 결과 dict를 proto 응답으로 돌려준다.
검색 로직은 Kafka 작업자와 같은 RecommendationSearch.recommend를 그대로 쓴다.
"""
from __future__ import annotations

import json
import logging
from typing import Any, Protocol

import grpc

from app.search_grpc import recommendation_pb2 as pb
from app.search_grpc import recommendation_pb2_grpc as pb_grpc

LOGGER = logging.getLogger(__name__)
# gRPC 호출은 저장된 대화 문맥 버전과 묶이지 않는다. Kafka 요청도 0을 보낸다.
UNVERSIONED_CONTEXT = 0
STRING_FIELDS = ("name", "description", "region", "city", "category", "source_category",
                 "tour_content_id", "image_url", "homepage_url")
DOUBLE_FIELDS = ("latitude", "longitude", "rerank_score")


class Recommender(Protocol):
    async def recommend(self, payload: dict[str, Any], request_id: str, context_version: int) -> dict[str, Any]: ...

    async def place_texts(self, place_ids: list[int]) -> dict[int, list[str]]: ...

    async def place_reviews(self, query: str, place_ids: list[int], limit_per_place: int) -> dict[int, list[dict[str, Any]]]: ...


def _optional(message: Any, field: str) -> Any:
    return getattr(message, field) if message.HasField(field) else None


def request_payload(request: pb.RecommendRequest) -> dict[str, Any]:
    """Kafka 요청 이벤트와 같은 모양의 payload를 만든다. 없는 필터는 None으로 둔다."""
    filters = request.filters
    area = None
    if filters.HasField("area"):
        area = {
            "type": pb.AreaType.Name(filters.area.type),
            "center": ({"lat": filters.area.center.lat, "lon": filters.area.center.lon}
                       if filters.area.HasField("center") else None),
            "radius_meters": _optional(filters.area, "radius_meters"),
        }
    payload = {
        "query": request.query,
        "ranking_mode": pb.RankingMode.Name(request.ranking_mode),
        "limit": request.limit,
        "filters": {
            "region": _optional(filters, "region"),
            "city": _optional(filters, "city"),
            "category": _optional(filters, "category"),
            "area": area,
            "exclude_place_ids": list(filters.exclude_place_ids),
            "legal_district_codes": list(filters.legal_district_codes),
        },
        "traceparent": _optional(request, "traceparent"),
        "tracestate": _optional(request, "tracestate"),
    }
    if request.HasField("spoken_query"):
        payload["spoken_query"] = request.spoken_query
    return payload


def _place_item(item: dict[str, Any]) -> pb.PlaceItem:
    present = {field: item[field] for field in STRING_FIELDS + DOUBLE_FIELDS if item.get(field) is not None}
    return pb.PlaceItem(
        place_id=item["place_id"],
        rank=item["rank"],
        semantic_score=float(item["semantic_score"]),
        evidence_chunks_json=json.dumps(item["evidence_chunks"], ensure_ascii=False, allow_nan=False),
        **{field: str(value) for field, value in present.items() if field in STRING_FIELDS},
        **{field: float(value) for field, value in present.items() if field in DOUBLE_FIELDS},
    )


def response_message(result: dict[str, Any]) -> pb.RecommendResponse:
    return pb.RecommendResponse(
        items=[_place_item(item) for item in result["items"]],
        candidate_count=result["candidate_count"],
        rerank_status=result["rerank_status"],
    )


class RecommendationServicer(pb_grpc.RecommendationSearchServicer):
    """잘못된 요청은 INVALID_ARGUMENT, 그 밖의 실패는 내부 오류 내용을 숨기고 INTERNAL로 돌려준다."""

    def __init__(self, search: Recommender) -> None:
        self._search = search

    async def Recommend(self, request: pb.RecommendRequest, context: grpc.aio.ServicerContext) -> pb.RecommendResponse:
        try:
            result = await self._search.recommend(request_payload(request), request.request_id, UNVERSIONED_CONTEXT)
        except ValueError as error:
            await context.abort(grpc.StatusCode.INVALID_ARGUMENT, str(error))
        except Exception:
            LOGGER.exception("gRPC recommendation failed: %s", request.request_id)
            await context.abort(grpc.StatusCode.INTERNAL, "Recommendation failed")
        return response_message(result)

    async def GetPlaceTexts(self, request: pb.PlaceTextsRequest, context: grpc.aio.ServicerContext) -> pb.PlaceTextsResponse:
        try:
            texts = await self._search.place_texts(list(request.place_ids))
        except Exception:
            LOGGER.exception("gRPC place texts failed")
            await context.abort(grpc.StatusCode.INTERNAL, "Place texts failed")
        return pb.PlaceTextsResponse(places=[pb.PlaceTexts(place_id=place_id, texts=found) for place_id, found in texts.items()])

    async def GetPlaceReviews(self, request: pb.PlaceReviewsRequest, context: grpc.aio.ServicerContext) -> pb.PlaceReviewsResponse:
        if not request.query.strip() or request.limit_per_place < 1:
            await context.abort(grpc.StatusCode.INVALID_ARGUMENT, "Query and a positive limit are required")
        try:
            reviews = await self._search.place_reviews(request.query, list(request.place_ids), request.limit_per_place)
        except Exception:
            LOGGER.exception("gRPC place reviews failed")
            await context.abort(grpc.StatusCode.INTERNAL, "Place reviews failed")
        return pb.PlaceReviewsResponse(places=[
            pb.PlaceReviews(place_id=place_id, evidence_chunks_json=json.dumps(found, ensure_ascii=False, allow_nan=False))
            for place_id, found in reviews.items()
        ])


async def start_grpc_server(search: Recommender, address: str) -> tuple[grpc.aio.Server, int]:
    """서버를 열고 실제로 묶인 포트를 함께 돌려준다. 포트 0이면 빈 포트를 고른다."""
    server = grpc.aio.server()
    pb_grpc.add_RecommendationSearchServicer_to_server(RecommendationServicer(search), server)
    port = server.add_insecure_port(address)
    await server.start()
    return server, port
