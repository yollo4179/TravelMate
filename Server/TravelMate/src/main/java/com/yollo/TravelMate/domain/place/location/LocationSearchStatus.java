package com.yollo.TravelMate.domain.place.location;

public enum LocationSearchStatus {
    OK,
    NO_RESULTS,
    NEED_LOCATION,
    AMBIGUOUS_PLACE,
    PLACE_NOT_FOUND,
    /** 찾았지만 추천할 수 있는 지역 밖이다. */
    OUTSIDE_COVERAGE,
    /** 기준 위치를 확인하는 외부 호출이 실패했다. */
    LOCATION_LOOKUP_FAILED,
    INVALID_RANGE,
    UNSUPPORTED_TRAVEL_MODE
}
