package com.yollo.TravelMate.domain.place.repository;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Distinct region and category values in places, read from the same table that search filters on. */
@Repository
@RequiredArgsConstructor
public class PlaceCoverageRepository {
    private final JdbcTemplate jdbc;

    public List<String> regions() {
        return jdbc.queryForList("SELECT DISTINCT region FROM places WHERE status = 'ACTIVE' AND region IS NOT NULL ORDER BY region", String.class);
    }

    /** Districts per region as places.city stores them (short names such as 종로, 중), for the app's area menus. */
    public List<RegionCity> regionCities() {
        return jdbc.query("""
                SELECT region, city FROM places
                WHERE status = 'ACTIVE' AND region IS NOT NULL AND city IS NOT NULL AND city <> ''
                GROUP BY region, city ORDER BY region, city
                """, (row, index) -> new RegionCity(row.getString("region"), row.getString("city")));
    }

    public record RegionCity(
            String region,
            String city
    ) {}

    public List<String> categories() {
        return jdbc.queryForList("SELECT DISTINCT category FROM places WHERE status = 'ACTIVE' AND category IS NOT NULL ORDER BY category", String.class);
    }
}
