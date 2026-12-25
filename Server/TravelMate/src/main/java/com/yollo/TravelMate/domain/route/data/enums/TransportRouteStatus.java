package com.yollo.TravelMate.domain.route.data.enums;

import com.yollo.TravelMate.domain.route.util.RouteValues;

/** 카카오 대중교통 길찾기 status. OK 외의 값도 정상 응답이라 예외로 던지지 않는다. */
public enum TransportRouteStatus {
    OK,
    STARTNODES_NULL,   // 출발지 주변 정류장·역 없음
    ENDNODES_NULL,     // 도착지 주변 정류장·역 없음
    EQUAL_POINTS,      // 출발지와 도착지가 같음
    INVALID_REQUEST,
    NO_RESULTS,
    UNKNOWN;

    public static TransportRouteStatus from(String providerStatus) {
        return RouteValues.parseEnum(TransportRouteStatus.class, providerStatus, UNKNOWN);
    }

    public boolean found() {
        return this == OK;
    }
}
