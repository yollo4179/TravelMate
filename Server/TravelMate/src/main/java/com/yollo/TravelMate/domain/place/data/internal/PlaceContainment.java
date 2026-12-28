package com.yollo.TravelMate.domain.place.data.internal;

/**
 * 장소 안에 있다고 자료에 적힌 종류.
 *
 * @param placeType 장소 종류 표의 id
 * @param evidenceText 그렇다고 말하는 원문
 */
public record PlaceContainment(
        long placeId,
        String placeType,
        String evidenceText
) {}
