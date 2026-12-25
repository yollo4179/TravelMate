package com.yollo.TravelMate.domain.place.repository;

/**
 * The great-circle distance the search filters on, kept in one place so a range check before the search draws the
 * same circle the search will. Parameters, in order: center latitude, center latitude, center longitude.
 */
final class PlaceDistanceSql {
    static final String HAS_COORDINATES = """
             latitude IS NOT NULL AND longitude IS NOT NULL
             AND latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180
            """;

    static final String DISTANCE_METERS = """
             6371000 * 2 * asin(sqrt(least(1.0,
                 power(sin(radians(latitude - ?) / 2), 2)
                 + cos(radians(?)) * cos(radians(latitude))
                 * power(sin(radians(longitude - ?) / 2), 2))))
            """;

    private PlaceDistanceSql() {}
}
