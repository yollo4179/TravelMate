package com.yollo.TravelMate.domain.place.repository;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import com.yollo.TravelMate.domain.place.data.internal.AnchorPlace;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

import lombok.RequiredArgsConstructor;

/** 기준 장소를 찾고 범위 안 장소를 센다. 비활성 장소와 좌표가 없는 장소는 기준이 될 수 없다. */
@Repository
@RequiredArgsConstructor
public class AnchorPlaceRepository {

    private static final RowMapper<AnchorPlace> ANCHOR = (row, number) -> new AnchorPlace(
            row.getLong("id"),
            row.getString("name"),
            row.getString("city"),
            row.getDouble("latitude"),
            row.getDouble("longitude")
    );

    private final JdbcTemplate jdbc;

    /** 이름, 괄호를 뺀 이름(BASE_NAME), 다른 이름(ALT_NAME) 순서로 보고 먼저 맞은 단계의 장소만 돌려준다. */
    public List<AnchorPlace> findByName(String name) {
        String normalized = normalize(name);
        return jdbc.query("""
                        WITH matched AS (
                            SELECT id AS place_id, 0 AS step FROM places
                            WHERE lower(regexp_replace(normalize(name, NFKC), '\\s+', '', 'g')) = ?
                            UNION ALL
                            SELECT place_id, CASE type WHEN 'BASE_NAME' THEN 1 ELSE 2 END FROM place_alias WHERE normalized_alias = ?
                        ), usable AS (
                            SELECT p.id, p.name, p.city, p.latitude, p.longitude, m.step
                            FROM places p JOIN matched m ON m.place_id = p.id
                            WHERE p.status = 'ACTIVE' AND """ + PlaceDistanceSql.HAS_COORDINATES + """
                        )
                        SELECT DISTINCT id, name, city, latitude, longitude FROM usable
                        WHERE step = (SELECT min(step) FROM usable) ORDER BY id
                        """,
                ANCHOR,
                normalized,
                normalized
        );
    }

    public Optional<AnchorPlace> findById(long placeId) {
        return jdbc.query(
                "SELECT id, name, city, latitude, longitude FROM places WHERE id = ? AND status = 'ACTIVE' AND "
                        + PlaceDistanceSql.HAS_COORDINATES,
                ANCHOR,
                placeId
        ).stream().findFirst();
    }

    /** 검색 서버와 같은 조건으로 센다. 뺀 장소의 하위 장소도 함께 빠진다. center가 null이면 거리로 거르지 않는다. */
    public long countCandidates(
            GeoPoint center,
            double radiusMeters,
            List<String> legalDistrictCodes,
            List<Long> excludePlaceIds
    ) {
        String excluded = joined(excludePlaceIds);
        Long count = jdbc.queryForObject("""
                        SELECT count(*) FROM places
                        WHERE status = 'ACTIVE'
                          AND (? = '' OR legal_district_code = ANY(string_to_array(?, ',')))
                          AND NOT (id = ANY(string_to_array(?, ',')::bigint[])
                                   OR COALESCE(parent_place_id = ANY(string_to_array(?, ',')::bigint[]), false))
                          AND (? OR (""" + PlaceDistanceSql.HAS_COORDINATES + " AND " + PlaceDistanceSql.DISTANCE_METERS + " <= ?))",
                Long.class,
                joined(legalDistrictCodes),
                joined(legalDistrictCodes),
                excluded,
                excluded,
                center == null,
                center == null ? 0.0 : center.latitude(),
                center == null ? 0.0 : center.latitude(),
                center == null ? 0.0 : center.longitude(),
                radiusMeters
        );
        return count == null ? 0 : count;
    }

    /** 띄어쓰기, 대소문자, 전각·반각 차이만 무시한다. place_alias.normalized_alias도 같은 모양으로 저장한다. */
    private static String normalize(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC).replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String joined(List<?> values) {
        return values.stream().map(String::valueOf).collect(Collectors.joining(","));
    }
}
