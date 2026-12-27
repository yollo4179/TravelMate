package com.yollo.TravelMate.domain.conversation.data;

import java.util.List;

import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.location.LocationQuery;

/**
 * 추천 작업에 저장해 둔 검색 조건. 다음 말이 이어지는 말이면 여기서 범위와 조건을 가져온다. 좌표는 없다.
 *
 * @param message 조건을 말한 원래 문장. "더 넓게" 같은 말은 조건이 아니어서 앞 문장을 그대로 둔다
 * @param query 라우터가 만든 검색어
 * @param searchContext 왼쪽에서 고른 지역과 지금까지 빼 달라고 한 장소, 없으면 null
 * @param selectedPlaceId 같은 이름의 장소 가운데 사용자가 고른 곳, 없으면 null
 * @param kakaoPlaceId 카카오 후보 가운데 사용자가 고른 곳, 없으면 null
 * @param wanted 말을 나눠 담은 조건과 실제로 쓴 범위. 분석하기 전에 끝난 작업이면 null
 * @param shownPlaceIds 이 추천 전까지 화면에 보여 준 장소
 * @param rest 몸 상태를 말해 안내만 한 질문에서 몸 상태를 뺀 나머지 바람. 안내하지 않았으면 null
 * @param bodyConditionIgnored 사용자가 몸 상태를 빼고 찾기로 한 뒤의 추천인가
 */
public record SearchMemory(
        String message,
        String query,
        PlaceSearchContext searchContext,
        Long selectedPlaceId,
        String kakaoPlaceId,
        LocationQuery wanted,
        List<Long> shownPlaceIds,
        RemainingWish rest,
        boolean bodyConditionIgnored
) {
    public SearchMemory {
        shownPlaceIds = shownPlaceIds == null ? List.of() : List.copyOf(shownPlaceIds);
    }

    public SearchMemory(
            String message,
            String query,
            PlaceSearchContext searchContext,
            Long selectedPlaceId,
            String kakaoPlaceId,
            LocationQuery wanted,
            List<Long> shownPlaceIds
    ) {
        this(message, query, searchContext, selectedPlaceId, kakaoPlaceId, wanted, shownPlaceIds, null, false);
    }

    /** 몸 상태를 뺀 나머지 바람을 말한 것처럼 이어 간다. */
    public SearchMemory withoutBodyCondition() {
        return new SearchMemory(rest.message(), rest.query(), searchContext, selectedPlaceId, kakaoPlaceId, wanted, shownPlaceIds, null, true);
    }

    public List<Long> excludedPlaceIds() {
        return searchContext == null ? List.of() : searchContext.excludePlaceIds();
    }
}
