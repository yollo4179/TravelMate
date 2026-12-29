package com.yollo.TravelMate.domain.place.location;

import java.util.List;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * LLM이 사용자의 말을 나눠 담은 결과. 좌표, 계산한 거리, 장소 ID는 담지 않는다.
 *
 * @param semanticQuery 위치와 범위 표현을 뺀 검색어
 * @param excludePlaceNames 빼 달라고 말한 장소 이름
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LocationQuery(
        String semanticQuery,
        Location location,
        Range range,
        List<String> excludePlaceNames
) {
    public LocationQuery {
        excludePlaceNames = List.copyOf(excludePlaceNames);
    }

    /** name은 NAMED_PLACE, city는 ADMIN_AREA일 때 채운다. 장소 이름과 구를 함께 말하면 둘 다 채운다. */
    public record Location(
            LocationType type,
            String name,
            String city
    ) {}

    /** 숫자는 사용자가 말했을 때만 있다. "근처"처럼 숫자가 없으면 phrase에 말한 그대로 담는다. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Range(
            Integer distanceMeters,
            Integer walkMinutes,
            TravelMode travelMode,
            String phrase
    ) {
        public static Range within(int meters) {
            return new Range(meters, null, null, null);
        }

        /** "강남역 쪽은?"의 "쪽"은 어디인지를 말할 뿐 범위가 아니다. */
        public boolean isSpoken() {
            return distanceMeters != null || walkMinutes != null || travelMode != null || phrase != null && !phrase.strip().equals("쪽");
        }
    }
}
