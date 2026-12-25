package com.yollo.TravelMate.domain.route.data.enums;

import com.yollo.TravelMate.domain.route.util.RouteValues;

/**
 * 카카오 도보 길찾기 status. OK 외의 값은 통신 오류가 아니라 "경로가 없다"는 정상 응답이므로
 * 예외로 던지지 않고 응답 DTO에 담아 호출자가 일정에서 어떻게 다룰지 정하게 한다.
 */
public enum WalkwayRouteStatus {
    OK,
    SAME_POINT,
    START_LINK_NOT_FOUND,
    END_LINK_NOT_FOUND,
    TOO_MANY_SEARCH_LINK,
    TOO_FAR_AWAY,
    ROUTE_RESULT_NOT_FOUND,
    UNKNOWN;

    public static WalkwayRouteStatus from(String providerStatus) {
        return RouteValues.parseEnum(WalkwayRouteStatus.class, providerStatus, UNKNOWN);
    }

    public boolean found() {
        return this == OK;
    }
}
