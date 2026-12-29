package com.yollo.TravelMate.domain.place.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.yollo.TravelMate.domain.place.data.internal.PlaceClosure;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class PlaceClosureRepository {

    private final JdbcTemplate jdbc;

    public List<PlaceClosure> findAll() {
        return jdbc.query(
                "SELECT place_id, scope, facility, sentence_pattern, starts_on, ends_on, repeats_yearly FROM place_closures",
                (row, number) -> new PlaceClosure(
                        row.getLong("place_id"),
                        PlaceClosure.Scope.valueOf(row.getString("scope")),
                        row.getString("facility"),
                        Optional.ofNullable(row.getString("sentence_pattern")).map(Pattern::compile).orElse(null),
                        row.getObject("starts_on", LocalDate.class),
                        row.getObject("ends_on", LocalDate.class),
                        row.getBoolean("repeats_yearly")
                )
        );
    }
}
