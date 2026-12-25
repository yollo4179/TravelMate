package com.yollo.TravelMate.domain.route.data.external;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 카카오맵 도보 길찾기(GET /v2/routing/walk) 응답 원본.
 * route는 status가 OK일 때만 온다. 거리는 미터, 시간은 초.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record KakaoWalkwayRouteExternalDto(
        String status,
        Route route) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Route(
            RouteProperties properties,
            List<Leg> legs) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RouteProperties(
            Integer totalDistance,
            Integer totalTime,
            String landingUrl) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Leg(
            LegProperties properties,
            List<Step> steps) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LegProperties(
            Integer distance,
            Integer time) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Step(
            StepProperties properties,
            Path path) {}

    /** x, y는 이 단계의 시작점이며 x=경도, y=위도. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StepProperties(
            Integer distance,
            String guidance,
            Integer time,
            Double x,
            Double y) {}

    /** points의 각 원소는 [x, y] = [경도, 위도]. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Path(List<List<Double>> points) {}
}
