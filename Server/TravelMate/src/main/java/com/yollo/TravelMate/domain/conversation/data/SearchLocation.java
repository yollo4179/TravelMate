package com.yollo.TravelMate.domain.conversation.data;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

/**
 * 앱이 이번 턴에만 보내는 위치 정보. 현재 좌표는 검색하는 동안 메모리에만 두고 로그, DB, LLM에 넘기지 않는다.
 *
 * @param current 현재 좌표. "내 근처"처럼 필요할 때만 온다
 * @param selectedPlaceId 사용자가 카드나 후보에서 고른 장소
 * @param kakaoPlaceId 사용자가 카카오 후보에서 고른 장소
 * @param radiusMeters 사용자가 넓히기로 고른 반경
 * @param previous 바로 앞 추천. 처음 묻는 말이면 null
 */
public record SearchLocation(
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) Position current,
        @Positive Long selectedPlaceId,
        @Pattern(regexp = "\\d{1,20}") String kakaoPlaceId,
        @Positive Integer radiusMeters,
        @Valid PreviousSearch previous
) {

    public static final SearchLocation NONE = new SearchLocation(null, null, null, null, null);

    public enum PreviousUse {
        CONTEXT,        // 새로 한 말이다. "강남역 쪽은?"처럼 위치만 말했으면 범위와 조건을 앞 추천에서 가져온다
        KEEP_LOCATION,  // 앞 추천에서 일부를 빼거나 넓히면서 조건을 더한 말이다. 위치를 말하지 않았으면 앞 기준과 범위를 쓴다
        WITHOUT_BODY_CONDITION, // 몸 상태 안내에서 "몸 상태는 빼고 찾아보기"를 골랐다. 서버가 남겨 둔 나머지 바람으로 찾는다
        WHOLE_REGION,   // 추천할 곳이 없던 검색을 구에서 전체 지역으로 넓힌다
        NEXT_CANDIDATES, // 같은 조건으로 다음 후보를 본다
        SIMILAR_TYPES,  // 말한 종류와 비슷한 종류로 다시 찾는다
        REPEAT;         // 같은 질문이다. 앱이 위치를 알아냈거나, 빼거나 넓혀 달라고만 해서 말을 다시 분석하지 않는다

        public boolean saysNothingNew() {
            return this != CONTEXT && this != KEEP_LOCATION;
        }

        /** 앞에서 나눠 담은 조건을 그대로 쓴다. 몸 상태를 빼면 남은 말로 다시 나눈다. */
        public boolean keepsWanted() {
            return saysNothingNew() && this != WITHOUT_BODY_CONDITION;
        }

        /** 추천할 곳이 없을 때 고른 다음 검색. */
        public boolean isSearchOption() {
            return keepsWanted() && this != REPEAT;
        }
    }

    /** 앞 추천의 조건은 서버에 저장한 것을 쓴다. 앱은 작업 번호만 보낸다. */
    public record PreviousSearch(
            @NotNull UUID jobId,
            @NotNull PreviousUse use
    ) {}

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
