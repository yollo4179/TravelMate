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
 * @param rest 몸 상태를 말해 좁혀 찾았거나 안내했으면 몸 상태를 뺀 나머지 바람, 아니면 null
 * @param bodyHandling 몸 상태를 말한 질문을 어떻게 다뤘는가. 이것이 대화에 남는 표시다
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
        BodyHandling bodyHandling
) {
    public SearchMemory {
        bodyHandling = bodyHandling == null ? BodyHandling.NONE : bodyHandling;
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
        this(message, query, searchContext, selectedPlaceId, kakaoPlaceId, wanted, shownPlaceIds, null, BodyHandling.NONE);
    }

    /** 이어지는 말에서 몸 상태가 판정에 다시 들어가지 않게, 나머지 바람을 처음부터 말한 것처럼 쓴다. 안내했으면 사용자가 빼기로 했을 때만 그렇게 한다. */
    public SearchMemory withoutBodyCondition(boolean chosenByUser) {
        boolean usesRest = bodyHandling == BodyHandling.NARROWED || bodyHandling == BodyHandling.GUIDED && chosenByUser;
        return usesRest
                ? new SearchMemory(rest.message(), rest.query(), searchContext, selectedPlaceId, kakaoPlaceId, wanted, shownPlaceIds, rest, bodyHandling)
                : this;
    }

    public List<Long> excludedPlaceIds() {
        return searchContext == null ? List.of() : searchContext.excludePlaceIds();
    }
}
