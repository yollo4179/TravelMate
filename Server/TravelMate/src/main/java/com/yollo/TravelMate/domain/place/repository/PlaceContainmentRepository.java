package com.yollo.TravelMate.domain.place.repository;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.yollo.TravelMate.domain.place.data.internal.ContainmentStatus;
import com.yollo.TravelMate.domain.place.data.internal.PlaceContainment;

import lombok.RequiredArgsConstructor;

/** 미리 읽어 둔 포함 관계. */
@Repository
@RequiredArgsConstructor
public class PlaceContainmentRepository {

    private final JdbcTemplate jdbc;

    /** 장소마다 안에 있다고 확인된 종류. 확인되지 않은 곳은 넣지 않는다. */
    public Map<Long, List<PlaceContainment>> findFound(
            Collection<Long> placeIds,
            Collection<String> placeTypes
    ) {
        if (placeIds.isEmpty() || placeTypes.isEmpty()) return Map.of();
        return jdbc.query("""
                        SELECT place_id, place_type, evidence_text FROM place_containment
                        WHERE status = ?
                          AND place_id = ANY(string_to_array(?, ',')::bigint[])
                          AND place_type = ANY(string_to_array(?, ','))
                        """,
                (row, number) -> new PlaceContainment(row.getLong("place_id"), row.getString("place_type"), row.getString("evidence_text")),
                ContainmentStatus.FOUND.name(),
                placeIds.stream().map(String::valueOf).collect(Collectors.joining(",")),
                String.join(",", placeTypes)
        ).stream().collect(Collectors.groupingBy(PlaceContainment::placeId));
    }
}
