package com.yollo.TravelMate.domain.route.data.enums;

import com.yollo.TravelMate.domain.route.util.RouteValues;

/** 대중교통 경로 하나가 쓰는 수단 조합. */
public enum TransportRouteType {
    BUS,
    SUBWAY,
    BUS_AND_SUBWAY,
    UNKNOWN;

    public static TransportRouteType from(String providerType) {
        return RouteValues.parseEnum(TransportRouteType.class, providerType, UNKNOWN);
    }
}
