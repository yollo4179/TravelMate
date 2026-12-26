package com.yollo.TravelMate.domain.conversation.data;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

/**
 * 앱이 이번 턴에만 보내는 위치 정보. 현재 좌표는 검색하는 동안 메모리에만 두고 로그, DB, LLM에 넘기지 않는다.
 *
 * @param current 현재 좌표. "내 근처"처럼 필요할 때만 온다
 * @param selectedPlaceId 사용자가 카드나 후보에서 고른 장소
 * @param kakaoPlaceId 사용자가 카카오 후보에서 고른 장소
 * @param radiusMeters 사용자가 넓히기로 고른 반경
 */
public record SearchLocation(
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) Position current,
        @Positive Long selectedPlaceId,
        @Pattern(regexp = "\\d{1,20}") String kakaoPlaceId,
        @Positive Integer radiusMeters
) {

    public static final SearchLocation NONE = new SearchLocation(null, null, null, null);

    /** 검사 애너테이션은 거절한 값을 로그에 적으므로 쓰지 않고, 값이 없는 오류로 생성자에서 거절한다. */
    public record Position(
            Double latitude,
            Double longitude
    ) {

        public Position {
            if (latitude == null || longitude == null) throw new IllegalArgumentException("현재 위치에 위도와 경도가 모두 있어야 합니다.");
            GeoPoint.of(latitude, longitude);
        }

        @Override
        public String toString() {
            return "Position[hidden]";
        }
    }

    public GeoPoint currentPoint() {
        return current == null ? null : GeoPoint.of(current.latitude(), current.longitude());
    }
}
