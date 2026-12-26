package com.yollo.TravelMate.domain.route.client;

import java.util.OptionalInt;

import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

/**
 * 두 지점 사이의 도보 시간을 구하는 방식.
 * 구현은 Kind 하나씩을 맡고, WalkTimeClient가 설정값에 맞는 하나만 골라 쓴다.
 * 자체 경로 서버를 붙일 때는 Kind 값과 구현 클래스 하나만 추가한다.
 */
public interface WalkTimeProvider {

    /** travelmate.route.walk-time-provider 설정값. */
    enum Kind { KAKAO, STRAIGHT_LINE }

    boolean supports(Kind kind);

    /** 도보 시간(분, 올림). 걸어갈 경로가 없으면 비어 있다. */
    OptionalInt execute(
            GeoPoint origin,
            GeoPoint destination);
}
