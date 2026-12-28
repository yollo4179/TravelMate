package com.yollo.TravelMate.domain.conversation.data;

import java.util.List;

import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousUse;

/**
 * 추천할 곳이 없을 때 사용자가 고를 수 있는 다음 검색. 앱은 label을 보이고, 고르면 use만 돌려보낸다.
 *
 * @param placeTypes 비슷한 곳을 찾을 때 말한 종류 대신 볼 종류
 * @param seenPlaceIds 다음 후보를 볼 때 이미 읽어서 건너뛸 장소
 */
public record SearchOption(
        PreviousUse use,
        String label,
        List<String> placeTypes,
        List<Long> seenPlaceIds
) {
    public SearchOption {
        placeTypes = placeTypes == null ? List.of() : List.copyOf(placeTypes);
        seenPlaceIds = seenPlaceIds == null ? List.of() : List.copyOf(seenPlaceIds);
    }
}
