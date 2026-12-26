package com.yollo.TravelMate.domain.place.location;

import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

/**
 * 위치 범위 검색 요청.
 *
 * @param region 시·도 필터, 없으면 null
 * @param currentLocation 앱이 보낸 현재 좌표, 없으면 null
 * @param selectedPlaceId 앱에서 고른 장소, 없으면 null
 */
public record LocationSearchRequest(
        String message,
        String region,
        GeoPoint currentLocation,
        Long selectedPlaceId
) {
    /** 현재 좌표가 로그에 남지 않게 있는지 여부만 적는다. */
    @Override
    public String toString() {
        return "LocationSearchRequest[region=" + region + ", hasCurrentLocation=" + (currentLocation != null)
                + ", selectedPlaceId=" + selectedPlaceId + "]";
    }
}
