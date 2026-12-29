package com.yollo.TravelMate.domain.place.location;

import java.util.List;

import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

import lombok.Builder;

/**
 * 위치 범위 검색 요청.
 *
 * @param region 시·도 필터, 없으면 null
 * @param city 앱에서 고른 구 필터, 없으면 null. 말한 구가 있으면 그쪽을 쓴다
 * @param category 분류 필터, 없으면 null
 * @param excludePlaceIds 이미 빼기로 한 장소
 * @param currentLocation 앱이 보낸 현재 좌표, 없으면 null
 * @param selectedPlaceId 앱에서 고른 장소, 없으면 null
 * @param kakaoPlaceId 카카오 후보에서 고른 장소, 없으면 null
 * @param radiusMeters 사용자가 넓히기로 고른 반경, 없으면 null. 말한 범위 대신 쓴다
 * @param resultCount 받을 장소 수
 */
@Builder(toBuilder = true)
public record LocationSearchRequest(
        String message,
        String region,
        String city,
        String category,
        List<Long> excludePlaceIds,
        GeoPoint currentLocation,
        Long selectedPlaceId,
        String kakaoPlaceId,
        Integer radiusMeters,
        int resultCount
) {

    /** 결과가 이보다 적으면 범위를 넓힐지 제안한다. */
    static final int ENOUGH_RESULTS = 3;

    public LocationSearchRequest {
        excludePlaceIds = excludePlaceIds == null ? List.of() : List.copyOf(excludePlaceIds);
        resultCount = resultCount == 0 ? ENOUGH_RESULTS : resultCount;
    }

    public LocationSearchRequest(
            String message,
            String region,
            GeoPoint currentLocation,
            Long selectedPlaceId
    ) {
        this(message, region, null, null, List.of(), currentLocation, selectedPlaceId, null, null, ENOUGH_RESULTS);
    }

    /** 현재 좌표가 로그에 남지 않게 있는지 여부만 적는다. */
    @Override
    public String toString() {
        return "LocationSearchRequest[region=" + region + ", hasCurrentLocation=" + (currentLocation != null)
                + ", selectedPlaceId=" + selectedPlaceId + "]";
    }
}
