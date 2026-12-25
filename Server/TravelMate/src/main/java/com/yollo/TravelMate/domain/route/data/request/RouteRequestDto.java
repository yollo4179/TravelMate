package com.yollo.TravelMate.domain.route.data.request;

import java.util.List;

import com.yollo.TravelMate.domain.route.data.enums.WalkwayRoutePreference;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;
import com.yollo.TravelMate.domain.route.exception.RouteErrorCode;
import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;

import lombok.Builder;

/**
 * 길찾기 요청. 도보와 대중교통이 함께 쓴다.
 * waypoints와 walkwayPreference는 도보에서만 쓰며, 대중교통 API에는 경유지 파라미터가 없다.
 */
@Builder
public record RouteRequestDto(
        GeoPoint origin,
        GeoPoint destination,
        List<GeoPoint> waypoints,
        WalkwayRoutePreference walkwayPreference) {

    /** 카카오 도보 길찾기가 받는 경유지 상한. */
    public static final int MAX_WAYPOINTS = 5;

    public RouteRequestDto {
        if (origin == null || destination == null) {
            throw new ErrorCodeException(RouteErrorCode.INVALID_REQUEST);
        }
        waypoints = waypoints == null ? List.of() : List.copyOf(waypoints);
        if (waypoints.size() > MAX_WAYPOINTS) {
            throw new ErrorCodeException(RouteErrorCode.INVALID_REQUEST);
        }
        walkwayPreference = walkwayPreference == null ? WalkwayRoutePreference.BROAD_FIRST : walkwayPreference;
    }

    public boolean hasWaypoints() {
        return !waypoints.isEmpty();
    }
}
