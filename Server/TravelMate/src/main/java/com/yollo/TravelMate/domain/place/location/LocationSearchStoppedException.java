package com.yollo.TravelMate.domain.place.location;

import java.util.List;

import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.PlaceChoice;

/** 검색 전에 끝나는 경우를 LocationSearchService까지 올린다. 밖으로는 응답의 status로만 나간다. */
class LocationSearchStoppedException extends RuntimeException {

    private final LocationSearchStatus status;
    private final transient List<PlaceChoice> choices;

    LocationSearchStoppedException(LocationSearchStatus status) {
        this(status, List.of());
    }

    LocationSearchStoppedException(
            LocationSearchStatus status,
            List<PlaceChoice> choices
    ) {
        super(status.name());
        this.status = status;
        this.choices = choices;
    }

    LocationSearchStatus status() {
        return status;
    }

    List<PlaceChoice> choices() {
        return choices;
    }
}
