package com.yollo.TravelMate.domain.place.location;

import java.util.List;

import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.PlaceChoice;

/** 검색 전에 끝나는 경우를 LocationSearchService까지 올린다. 밖으로는 응답의 status로만 나간다. */
class LocationSearchStoppedException extends RuntimeException {

    private final LocationSearchStatus status;
    private final transient List<PlaceChoice> choices;
    private final transient KakaoAnchor kakaoAnchor;

    LocationSearchStoppedException(LocationSearchStatus status) {
        this(status, List.of(), null);
    }

    LocationSearchStoppedException(
            LocationSearchStatus status,
            List<PlaceChoice> choices
    ) {
        this(status, choices, null);
    }

    /** 카카오에서 찾은 곳이 여럿이다. 후보의 구 이름은 카카오 주소라 싣지 않고, 보여 줄 때 다시 찾는다. */
    LocationSearchStoppedException(KakaoAnchor ambiguous) {
        this(LocationSearchStatus.AMBIGUOUS_PLACE, List.of(), ambiguous);
    }

    private LocationSearchStoppedException(
            LocationSearchStatus status,
            List<PlaceChoice> choices,
            KakaoAnchor kakaoAnchor
    ) {
        super(status.name());
        this.status = status;
        this.choices = choices;
        this.kakaoAnchor = kakaoAnchor;
    }

    LocationSearchStatus status() {
        return status;
    }

    List<PlaceChoice> choices() {
        return choices;
    }

    KakaoAnchor kakaoAnchor() {
        return kakaoAnchor;
    }
}
