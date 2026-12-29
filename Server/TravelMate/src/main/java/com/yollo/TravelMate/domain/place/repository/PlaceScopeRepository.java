package com.yollo.TravelMate.domain.place.repository;

import java.util.Optional;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Where places of one district lie relative to the app's pin, read from the same rows and circle the search uses. */
@Repository
@RequiredArgsConstructor
public class PlaceScopeRepository {
    private final JdbcTemplate jdbc;

    public long countInside(
            String region,
            String city,
            PlaceSearchRequest.SearchArea area
    ) {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM places WHERE status = 'ACTIVE' AND legal_district_code IN (SELECT code FROM legal_district_names"
                        + " WHERE region_name = ? AND district_name = ?) AND " + PlaceDistanceSql.HAS_COORDINATES
                        + " AND " + PlaceDistanceSql.DISTANCE_METERS + " <= ?",
                Long.class,
                region,
                city,
                area.center().lat(),
                area.center().lat(),
                area.center().lon(),
                area.radiusMeters()
        );
        return count == null ? 0 : count;
    }

    /** The district of the place nearest the pin, so LiLi can say where the range is instead of coordinates. */
    public Optional<String> nearestCity(PlaceSearchRequest.SearchArea area) {
        return jdbc.queryForList(
                "SELECT city FROM places WHERE status = 'ACTIVE' AND city IS NOT NULL AND city <> '' AND " + PlaceDistanceSql.HAS_COORDINATES
                        + " ORDER BY " + PlaceDistanceSql.DISTANCE_METERS + " LIMIT 1",
                String.class,
                area.center().lat(),
                area.center().lat(),
                area.center().lon()
        ).stream().findFirst();
    }
}
