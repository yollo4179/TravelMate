package com.yollo.TravelMate.domain.place.repository;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.yollo.TravelMate.domain.place.data.internal.WalkablePlace;

import lombok.RequiredArgsConstructor;

/** 몸 상태를 말한 질문에 추천할 수 있는, 다닐 수 있다고 자료에 적힌 장소. */
@Repository
@RequiredArgsConstructor
public class WalkablePlaceRepository {

    private final JdbcTemplate jdbc;

    public Map<Long, WalkablePlace> findAll() {
        return jdbc.query(
                "SELECT place_id, basis, fact FROM place_walkable",
                (row, number) -> new WalkablePlace(
                        row.getLong("place_id"),
                        WalkablePlace.Basis.valueOf(row.getString("basis")),
                        row.getString("fact")
                )
        ).stream().collect(Collectors.toMap(WalkablePlace::placeId, Function.identity()));
    }

    /** 다닐 수 있다고 적힌 자료가 없어 후보에서 뺄 장소. */
    public List<Long> findUnconfirmedIds() {
        return jdbc.queryForList("""
                SELECT id FROM places p
                WHERE status = 'ACTIVE' AND NOT EXISTS (SELECT 1 FROM place_walkable w WHERE w.place_id = p.id)
                ORDER BY id
                """, Long.class);
    }
}
