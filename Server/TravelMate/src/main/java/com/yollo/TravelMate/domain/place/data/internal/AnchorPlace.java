package com.yollo.TravelMate.domain.place.data.internal;

/** 거리의 기준이 되는 장소. */
public record AnchorPlace(
        long id,
        String name,
        String city,
        double latitude,
        double longitude
) {}
