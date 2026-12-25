package com.yollo.TravelMate.domain.route.data.external;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 카카오맵 대중교통 길찾기(GET /v2/routing/publictraffic) 응답 원본.
 * routes는 status가 OK일 때만 온다. landingURL은 경로별이 아니라 최상위 properties에 하나만 있다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record KakaoTransportRouteExternalDto(
        String status,
        SearchProperties properties,
        List<Route> routes) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SearchProperties(
            Integer total,
            Integer bus,
            Integer subway,
            Integer busAndSubway,
            @JsonProperty("landingURL") String landingUrl) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Route(
            RouteProperties properties,
            List<Step> steps) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RouteProperties(
            String type,
            Integer totalDistance,
            Integer totalTime,
            Integer transfers,
            Fare fare) {}

    /** value는 원 단위 요금. 카카오 문서는 min/max의 단위를 따로 밝히지 않는다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Fare(
            Integer value,
            Integer min,
            Integer max) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Step(
            StepProperties properties,
            Path path) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StepProperties(
            String guidance,
            String type,
            Integer distance,
            Integer time,
            List<Stop> stops,
            List<Vehicle> vehicles) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Stop(String name) {}

    /** type은 간선·지선·광역 등 카카오가 바꿀 수 있는 세부 명칭이라 문자열로 둔다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Vehicle(
            String type,
            String name) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Path(List<List<Double>> points) {}
}
