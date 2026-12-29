package com.yollo.TravelMate.domain.place.source.tourapi.code;

public enum TourPlaceProcessingReason {
    PARSE_FAILED,
    INVALID_COORDINATES,
    DUPLICATE_SUSPECTED,
    INDEXED,
    INDEXED_WITHOUT_SEARCHABLE_CONTENT
}
