package com.yollo.TravelMate.domain.route.data.enums;

/** 도보 경로 선호. 카카오 도보 길찾기 route_mode 값과 이름을 맞춘다. */
public enum WalkwayRoutePreference {
    BROAD_FIRST,  // 넓은 길 우선 (카카오 기본값)
    SHORTEST,     // 최단 경로
    ACCESSIBLE    // 편안한 길: 계단·경사를 피해야 하는 일정에 쓴다
}
