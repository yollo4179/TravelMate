package com.yollo.TravelMate.domain.route.service;

import java.util.OptionalInt;

import org.springframework.stereotype.Service;

import com.yollo.TravelMate.domain.route.client.KakaoRoutingGateway;
import com.yollo.TravelMate.domain.route.data.external.KakaoTransportRouteExternalDto;
import com.yollo.TravelMate.domain.route.data.request.RouteRequestDto;
import com.yollo.TravelMate.domain.route.data.response.KakaoTransportRouteResponseDto;
import com.yollo.TravelMate.domain.route.exception.RouteErrorCode;
import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;

import lombok.RequiredArgsConstructor;

/** 카카오맵 대중교통 길찾기(GET /v2/routing/publictraffic). 좌표는 X=경도, Y=위도(WGS84). */
@Service
@RequiredArgsConstructor
public class KakaoTransportService {

    private static final String TRANSPORT_PATH = "/v2/routing/publictraffic";

    private final KakaoRoutingGateway gateway;

    /** 후보 중 가장 빠른 대중교통 경로의 소요 시간(분, 올림). 경로가 없으면 비어 있다. */
    public OptionalInt fetchDurationMinutes(RouteRequestDto request) {
        return fetchRoute(request).fastestRoute()
                .map(route -> OptionalInt.of(route.durationMinutes()))
                .orElse(OptionalInt.empty());
    }

    /** 대중교통 후보 경로 전체: 수단·환승·요금·단계·정류장·좌표. */
    public KakaoTransportRouteResponseDto fetchRoute(RouteRequestDto request) {
        // 대중교통 API에는 경유지 파라미터가 없다. 조용히 버리면 경유지를 거친 시간이라고 오해하게 된다.
        if (request.hasWaypoints()) {
            throw new ErrorCodeException(RouteErrorCode.INVALID_REQUEST);
        }
        KakaoTransportRouteExternalDto external = gateway.get(
                TRANSPORT_PATH,
                uriBuilder -> KakaoRoutingGateway.endpointParams(uriBuilder, request),
                KakaoTransportRouteExternalDto.class);
        return KakaoTransportRouteResponseDto.from(external);
    }
}
