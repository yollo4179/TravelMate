package com.yollo.TravelMate.domain.route.data.response;

import java.util.List;
import java.util.Optional;

import com.yollo.TravelMate.domain.route.data.enums.WalkwayRouteStatus;
import com.yollo.TravelMate.domain.route.data.external.KakaoWalkwayRouteExternalDto;
import com.yollo.TravelMate.domain.route.util.RouteValues;

import lombok.Builder;

/**
 * 도보 길찾기 결과. 거리·시간은 카카오가 계산한 값이며 LLM이 추정하지 않는다.
 * status가 OK가 아니면 거리·시간은 null, legs는 빈 목록이다.
 */
@Builder
public record KakaoWalkwayRouteResponseDto(
        WalkwayRouteStatus status,
        Integer distanceMeters,
        Integer durationSeconds,
        Integer durationMinutes,
        String landingUrl,
        List<Leg> legs) {

    public KakaoWalkwayRouteResponseDto {
        legs = legs == null ? List.of() : List.copyOf(legs);
    }

    public boolean found() {
        return status.found();
    }

    public static KakaoWalkwayRouteResponseDto from(KakaoWalkwayRouteExternalDto external) {
        WalkwayRouteStatus status = WalkwayRouteStatus.from(external.status());
        KakaoWalkwayRouteExternalDto.Route route = external.route();
        if (!status.found() || route == null || route.properties() == null) {
            // OK인데 route가 없으면 응답 계약이 깨진 것이므로 OK로 보고하지 않는다.
            return KakaoWalkwayRouteResponseDto.builder()
                    .status(status.found() ? WalkwayRouteStatus.UNKNOWN : status)
                    .build();
        }
        int seconds = RouteValues.orZero(route.properties().totalTime());
        return KakaoWalkwayRouteResponseDto.builder()
                .status(WalkwayRouteStatus.OK)
                .distanceMeters(RouteValues.orZero(route.properties().totalDistance()))
                .durationSeconds(seconds)
                .durationMinutes(RouteValues.ceilMinutes(seconds))
                .landingUrl(route.properties().landingUrl())
                .legs(RouteValues.orEmpty(route.legs()).stream().map(Leg::from).toList())
                .build();
    }

    /** 출발지·경유지·도착지 사이 한 구간. */
    @Builder
    public record Leg(
            int distanceMeters,
            int durationSeconds,
            List<Step> steps) {

        static Leg from(KakaoWalkwayRouteExternalDto.Leg leg) {
            KakaoWalkwayRouteExternalDto.LegProperties properties = Optional.ofNullable(leg.properties())
                    .orElse(new KakaoWalkwayRouteExternalDto.LegProperties(null, null));
            return Leg.builder()
                    .distanceMeters(RouteValues.orZero(properties.distance()))
                    .durationSeconds(RouteValues.orZero(properties.time()))
                    .steps(RouteValues.orEmpty(leg.steps()).stream().map(Step::from).toList())
                    .build();
        }
    }

    /** 안내 한 단계. path는 지도에 그릴 [경도, 위도] 좌표 목록이다. */
    @Builder
    public record Step(
            int distanceMeters,
            int durationSeconds,
            String guidance,
            Double startLongitude,
            Double startLatitude,
            List<List<Double>> path) {

        static Step from(KakaoWalkwayRouteExternalDto.Step step) {
            KakaoWalkwayRouteExternalDto.StepProperties properties = Optional.ofNullable(step.properties())
                    .orElse(new KakaoWalkwayRouteExternalDto.StepProperties(null, null, null, null, null));
            return Step.builder()
                    .distanceMeters(RouteValues.orZero(properties.distance()))
                    .durationSeconds(RouteValues.orZero(properties.time()))
                    .guidance(properties.guidance())
                    .startLongitude(properties.x())
                    .startLatitude(properties.y())
                    .path(step.path() == null ? List.of() : RouteValues.orEmpty(step.path().points()))
                    .build();
        }
    }
}
