package com.yollo.TravelMate.domain.place.location;

/** 기준 위치의 종류마다 기준점을 구하는 방식. LocationSearchService가 종류에 맞는 하나만 고른다. */
public interface AnchorResolver {

    boolean supports(LocationType type);

    /** 기준점을 정할 수 없으면 이유(status)를 담은 LocationSearchStoppedException을 던진다. */
    SearchAnchor execute(
            LocationQuery.Location location,
            LocationSearchRequest request
    );
}
