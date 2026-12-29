package com.yollo.TravelMate.domain.place.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard.VisitCondition;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class PlaceCardRepository {

    private final JdbcTemplate jdbc;

    public Map<Long, PlaceCard> findByIds(Collection<Long> placeIds) {
        return jdbc.query("""
                        SELECT p.id, p.category, p.source_category, p.description, v.type, v.quote, v.source, v.source_url,
                               c.old_value AS outdated_sentence
                        FROM places p
                        LEFT JOIN LATERAL (
                            SELECT * FROM place_visit_conditions WHERE place_id = p.id ORDER BY type LIMIT 1
                        ) v ON true
                        LEFT JOIN place_corrections c ON c.place_id = p.id AND c.field = 'outdated_sentence'
                        WHERE p.id = ANY(string_to_array(?, ',')::bigint[])
                        """,
                (row, number) -> card(row),
                placeIds.stream().map(String::valueOf).collect(Collectors.joining(","))
        ).stream().collect(Collectors.toMap(PlaceCard::placeId, Function.identity()));
    }

    /** 종류를 확인하는 데 필요한 것만. */
    public record CatalogPlace(
            long placeId,
            String name,
            String sourceCategory
    ) {}

    public List<CatalogPlace> findActive() {
        return jdbc.query(
                "SELECT id, name, source_category FROM places WHERE status = 'ACTIVE' ORDER BY id",
                (row, number) -> new CatalogPlace(row.getLong("id"), row.getString("name"), row.getString("source_category"))
        );
    }

    private static PlaceCard card(ResultSet row) throws SQLException {
        String type = row.getString("type");
        String outdated = row.getString("outdated_sentence");
        String introduction = introduction(row.getString("description"), row.getString("category"), row.getString("source_category"));
        return new PlaceCard(
                row.getLong("id"),
                row.getString("source_category"),
                outdated == null || introduction == null ? introduction : introduction.replace(outdated, "").strip(),
                type == null ? null : new VisitCondition(
                        PlaceCard.Type.valueOf(type),
                        row.getString("quote"),
                        row.getString("source"),
                        row.getString("source_url")
                ),
                outdated
        );
    }

    /** 수집할 때 설명 앞에 "관광지. 고궁. "처럼 분류를 붙여 저장했다. */
    private static String introduction(
            String description,
            String category,
            String sourceCategory
    ) {
        if (description == null) return null;
        String prefix = category + ". " + sourceCategory + ". ";
        return description.startsWith(prefix) ? description.substring(prefix.length()) : description;
    }
}
