package com.yollo.TravelMate.domain.route.service;

import java.util.List;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.web.util.UriBuilder;

import com.yollo.TravelMate.domain.route.client.KakaoRoutingGateway;
import com.yollo.TravelMate.domain.route.data.external.KakaoWalkwayRouteExternalDto;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;
import com.yollo.TravelMate.domain.route.data.request.RouteRequestDto;
import com.yollo.TravelMate.domain.route.data.response.KakaoWalkwayRouteResponseDto;

import lombok.RequiredArgsConstructor;

/** 카카오맵 도보 길찾기(GET /v2/routing/walk). 좌표는 X=경도, Y=위도(WGS84). */
@Service
@RequiredArgsConstructor
public class KakaoWalkwayService {

    private static final String WALK_PATH = "/v2/routing/walk";
    private static final String LIST_DELIMITER = ",";

    private final KakaoRoutingGateway gateway;

    /** 도보 소요 시간(분, 올림). 경로가 없으면 비어 있다. */
    public OptionalInt fetchDurationMinutes(RouteRequestDto request) {
        KakaoWalkwayRouteResponseDto route = fetchRoute(request);
        return route.found() ? OptionalInt.of(route.durationMinutes()) : OptionalInt.empty();
    }

    /** 도보 경로 전체: 거리·시간·구간·안내·좌표. */
    public KakaoWalkwayRouteResponseDto fetchRoute(RouteRequestDto request) {
        KakaoWalkwayRouteExternalDto external = gateway.get(
                WALK_PATH,
                uriBuilder -> walkParams(uriBuilder, request),
                KakaoWalkwayRouteExternalDto.class);
        return KakaoWalkwayRouteResponseDto.from(external);
    }

    private static UriBuilder walkParams(
            UriBuilder uriBuilder,
            RouteRequestDto request) {
        KakaoRoutingGateway.endpointParams(uriBuilder, request)
                .queryParam("route_mode", request.walkwayPreference().name());
        if (request.hasWaypoints()) {
            uriBuilder.queryParam("via_x", joined(request.waypoints(), point -> String.valueOf(point.longitude())))
                    .queryParam("via_y", joined(request.waypoints(), point -> String.valueOf(point.latitude())));
        }
        return uriBuilder;
    }

    private static String joined(
            List<GeoPoint> points,
            Function<GeoPoint, String> value) {
        return points.stream().map(value).collect(Collectors.joining(LIST_DELIMITER));
    }
}
