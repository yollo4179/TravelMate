package com.yollo.TravelMate.domain.place.data.internal;

/** 새 장소와 이름·위치가 비슷한 기존 장소. 기존 장소에 좌표가 없으면 거리는 null이다. */
public record SimilarPlace(
        long placeId,
        String name,
        Double distanceMeters
) {}
