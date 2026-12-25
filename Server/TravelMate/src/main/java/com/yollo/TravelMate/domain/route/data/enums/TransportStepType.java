package com.yollo.TravelMate.domain.route.data.enums;

import com.yollo.TravelMate.domain.route.util.RouteValues;

/** 대중교통 경로의 한 단계가 쓰는 수단. 환승 사이 걷는 구간은 WALKING이다. */
public enum TransportStepType {
    BUS,
    SUBWAY,
    WALKING,
    UNKNOWN;

    public static TransportStepType from(String providerType) {
        return RouteValues.parseEnum(TransportStepType.class, providerType, UNKNOWN);
    }
}
