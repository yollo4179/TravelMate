package com.yollo.TravelMate.domain.place.location;

import java.util.List;

import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;

/**
 * 추천 이유에 쓰는 거리와 시간은 이 응답의 값만 쓴다. LLM이 계산하지 않는다.
 *
 * @param appliedLocation 실제로 적용한 기준과 범위. 검색하지 않고 끝나면 null
 * @param candidateCount 범위 안 장소 수
 * @param ambiguousPlaces AMBIGUOUS_PLACE일 때 사용자가 고를 후보
 * @param kakaoAnchor 기준 위치를 카카오에서 찾았을 때만 있다. 이때 거리를 저장하면 좌표를 되짚을 수 있다
 * @param suggestedExpansion 결과가 부족할 때 제안하는 한 단계 넓은 반경. 자동으로 넓히지 않는다
 */
public record LocationSearchResponse(
        LocationSearchStatus status,
        AppliedLocation appliedLocation,
        long candidateCount,
        List<Item> results,
        List<PlaceChoice> ambiguousPlaces,
        Expansion suggestedExpansion,
        KakaoAnchor kakaoAnchor
) {
    /** 원으로 거르지 않는 종류(ADMIN_AREA, NONE)는 radiusMeters가 null이다. */
    public record AppliedLocation(
            LocationType type,
            String label,
            Integer radiusMeters,
            Integer walkMinutes
    ) {}

    public record Item(
            PlaceSemanticSearchResult place,
            Integer distanceMeters,
            Integer estimatedWalkMinutes
    ) {}

    public record PlaceChoice(
            long placeId,
            String name,
            String city
    ) {}

    public record Expansion(
            int radiusMeters,
            long candidateCount
    ) {}

    static LocationSearchResponse stopped(LocationSearchStoppedException stop) {
        return new LocationSearchResponse(stop.status(), null, 0, List.of(), stop.choices(), null, stop.kakaoAnchor());
    }
}
