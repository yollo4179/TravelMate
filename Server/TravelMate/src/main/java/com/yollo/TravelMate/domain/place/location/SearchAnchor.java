package com.yollo.TravelMate.domain.place.location;

import com.yollo.TravelMate.domain.place.data.internal.AnchorPlace;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

/**
 * 검색의 기준.
 *
 * @param center 원의 중심. 원으로 거르지 않으면 null
 * @param city 구 필터, 없으면 null
 * @param placeId 기준 장소. 결과에서 빼야 하므로 들고 있는다. 장소가 아니면 null
 */
public record SearchAnchor(
        LocationType type,
        String label,
        GeoPoint center,
        String city,
        Long placeId
) {
    static SearchAnchor of(
            LocationType type,
            AnchorPlace place
    ) {
        return new SearchAnchor(type, place.name(), GeoPoint.of(place.latitude(), place.longitude()), null, place.id());
    }
}
