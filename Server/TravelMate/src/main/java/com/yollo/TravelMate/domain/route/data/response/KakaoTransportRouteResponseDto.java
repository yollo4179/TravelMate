package com.yollo.TravelMate.domain.route.data.response;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.yollo.TravelMate.domain.route.data.enums.TransportRouteStatus;
import com.yollo.TravelMate.domain.route.data.enums.TransportRouteType;
import com.yollo.TravelMate.domain.route.data.enums.TransportStepType;
import com.yollo.TravelMate.domain.route.data.external.KakaoTransportRouteExternalDto;
import com.yollo.TravelMate.domain.route.util.RouteValues;

import lombok.Builder;

/**
 * 대중교통 길찾기 결과. 카카오는 후보 경로를 여러 개 돌려주므로 routes를 모두 담고,
 * 가장 빠른 경로는 fastestRoute()로 고른다. status가 OK가 아니면 routes는 빈 목록이다.
 */
@Builder
public record KakaoTransportRouteResponseDto(
        TransportRouteStatus status,
        String landingUrl,
        int totalRouteCount,
        int busRouteCount,
        int subwayRouteCount,
        int busAndSubwayRouteCount,
        List<Route> routes) {

    public KakaoTransportRouteResponseDto {
        routes = routes == null ? List.of() : List.copyOf(routes);
    }

    public boolean found() {
        return status.found() && !routes.isEmpty();
    }

    public Optional<Route> fastestRoute() {
        return routes.stream().min(Comparator.comparingInt(Route::durationSeconds));
    }

    public static KakaoTransportRouteResponseDto from(KakaoTransportRouteExternalDto external) {
        TransportRouteStatus status = TransportRouteStatus.from(external.status());
        KakaoTransportRouteExternalDto.SearchProperties properties = Optional.ofNullable(external.properties())
                .orElse(new KakaoTransportRouteExternalDto.SearchProperties(null, null, null, null, null));
        List<Route> routes = status.found()
                ? RouteValues.orEmpty(external.routes()).stream().map(Route::from).toList()
                : List.of();
        return KakaoTransportRouteResponseDto.builder()
                .status(status)
                .landingUrl(properties.landingUrl())
                .totalRouteCount(RouteValues.orZero(properties.total()))
                .busRouteCount(RouteValues.orZero(properties.bus()))
                .subwayRouteCount(RouteValues.orZero(properties.subway()))
                .busAndSubwayRouteCount(RouteValues.orZero(properties.busAndSubway()))
                .routes(routes)
                .build();
    }

    /** 후보 경로 하나. 거리는 미터, 시간은 초, 요금은 원. */
    @Builder
    public record Route(
            TransportRouteType type,
            int distanceMeters,
            int durationSeconds,
            int durationMinutes,
            int transfers,
            Integer fareWon,
            Integer fareMin,
            Integer fareMax,
            List<Step> steps) {

        public Route {
            steps = steps == null ? List.of() : List.copyOf(steps);
        }

        static Route from(KakaoTransportRouteExternalDto.Route route) {
            KakaoTransportRouteExternalDto.RouteProperties properties = Optional.ofNullable(route.properties())
                    .orElse(new KakaoTransportRouteExternalDto.RouteProperties(null, null, null, null, null));
            KakaoTransportRouteExternalDto.Fare fare = Optional.ofNullable(properties.fare())
                    .orElse(new KakaoTransportRouteExternalDto.Fare(null, null, null));
            int seconds = RouteValues.orZero(properties.totalTime());
            return Route.builder()
                    .type(TransportRouteType.from(properties.type()))
                    .distanceMeters(RouteValues.orZero(properties.totalDistance()))
                    .durationSeconds(seconds)
                    .durationMinutes(RouteValues.ceilMinutes(seconds))
                    .transfers(RouteValues.orZero(properties.transfers()))
                    .fareWon(fare.value())
                    .fareMin(fare.min())
                    .fareMax(fare.max())
                    .steps(RouteValues.orEmpty(route.steps()).stream().map(Step::from).toList())
                    .build();
        }
    }

    /** 경로의 한 단계. stopNames는 타고 지나는 정류장·역 이름 순서다. */
    @Builder
    public record Step(
            TransportStepType type,
            String guidance,
            int distanceMeters,
            int durationSeconds,
            List<String> stopNames,
            List<Vehicle> vehicles,
            List<List<Double>> path) {

        static Step from(KakaoTransportRouteExternalDto.Step step) {
            KakaoTransportRouteExternalDto.StepProperties properties = Optional.ofNullable(step.properties())
                    .orElse(new KakaoTransportRouteExternalDto.StepProperties(null, null, null, null, null, null));
            return Step.builder()
                    .type(TransportStepType.from(properties.type()))
                    .guidance(properties.guidance())
                    .distanceMeters(RouteValues.orZero(properties.distance()))
                    .durationSeconds(RouteValues.orZero(properties.time()))
                    .stopNames(RouteValues.orEmpty(properties.stops()).stream()
                            .map(KakaoTransportRouteExternalDto.Stop::name)
                            .toList())
                    .vehicles(RouteValues.orEmpty(properties.vehicles()).stream()
                            .map(vehicle -> new Vehicle(vehicle.type(), vehicle.name()))
                            .toList())
                    .path(step.path() == null ? List.of() : RouteValues.orEmpty(step.path().points()))
                    .build();
        }
    }

    /** 노선. type은 간선·지선·광역 같은 카카오 세부 명칭, name은 노선 번호나 이름. */
    public record Vehicle(
            String type,
            String name) {}
}
