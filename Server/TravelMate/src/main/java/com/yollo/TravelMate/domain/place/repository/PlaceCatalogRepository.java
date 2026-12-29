package com.yollo.TravelMate.domain.place.repository;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.yollo.TravelMate.domain.place.data.internal.PlaceCreateCommand;
import com.yollo.TravelMate.domain.place.data.internal.SimilarPlace;
import com.yollo.TravelMate.util.VectorUtil;

@Repository
public class PlaceCatalogRepository {

    private static final Logger log = LoggerFactory.getLogger(PlaceCatalogRepository.class);

    private final JdbcTemplate jdbcTemplate;

    public PlaceCatalogRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 같은 장소로 합친 contentid도 이미 있는 것으로 본다. */
    public boolean existsByTourContentId(String tourContentId) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "select exists (select 1 from places where tour_content_id = ?)"
                        + " or exists (select 1 from place_merged_contents where tour_content_id = ?)",
                Boolean.class,
                tourContentId,
                tourContentId
        ));
    }

    public Long findIdByTourContentId(String tourContentId) {
        List<Long> placeIds = jdbcTemplate.query(
                "select id from places where tour_content_id = ?",
                (resultSet, rowNumber) -> resultSet.getLong("id"),
                tourContentId
        );
        return placeIds.isEmpty() ? null : placeIds.get(0);
    }

    /** 이미 있는 장소는 새 지역 코드만 채운다. 코드가 그대로면 변경 이벤트가 나가지 않게 건드리지 않는다. */
    public int updateLegalDistrictCode(
            String tourContentId,
            String legalDistrictCode
    ) {
        return jdbcTemplate.update(
                "update places set legal_district_code = ? where tour_content_id = ? and legal_district_code is distinct from ?",
                legalDistrictCode,
                tourContentId,
                legalDistrictCode
        );
    }

    /** 반경 안의 장소와, 위치를 알 수 없는 장소. */
    public List<SimilarPlace> findNearby(
            double latitude,
            double longitude,
            int radiusMeters
    ) {
        return jdbcTemplate.query(
                "select id, name, distance from (select id, name, case when " + PlaceDistanceSql.HAS_COORDINATES
                        + " then " + PlaceDistanceSql.DISTANCE_METERS + " end as distance from places) nearby"
                        + " where distance is null or distance <= ? order by distance",
                (resultSet, rowNumber) -> new SimilarPlace(
                        resultSet.getLong("id"),
                        resultSet.getString("name"),
                        resultSet.getObject("distance", Double.class)
                ),
                latitude,
                latitude,
                longitude,
                radiusMeters
        );
    }

    public void insertBatch(List<PlaceCreateCommand> commands) {
        if (commands.isEmpty()) {
            return;
        }

        String sql = """
                insert into places (name, description, region, city, legal_district_code, category, source_category,
                                    latitude, longitude, tour_content_id, tour_content_type_id,
                                    image_url, homepage_url, embedding)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::vector)
                on conflict (tour_content_id) do nothing
                """;

        jdbcTemplate.batchUpdate(
                sql,
                commands,
                commands.size(),
                (preparedStatement, command) -> {
                    preparedStatement.setString(1, command.name());
                    preparedStatement.setString(2, command.description());
                    preparedStatement.setString(3, command.region());
                    preparedStatement.setString(4, command.city());
                    preparedStatement.setString(5, command.legalDistrictCode());
                    preparedStatement.setString(6, command.category());
                    preparedStatement.setString(7, command.sourceCategory());
                    preparedStatement.setObject(8, command.latitude());
                    preparedStatement.setObject(9, command.longitude());
                    preparedStatement.setString(10, command.tourContentId());
                    preparedStatement.setString(11, command.tourContentTypeId());
                    preparedStatement.setString(12, command.imageUrl());
                    preparedStatement.setString(13, command.homepageUrl());
                    preparedStatement.setString(
                            14,
                            command.embedding() == null
                                    ? null
                                    : VectorUtil.toVectorString(command.embedding())
                    );
                    if (command.embedding() == null) {
                        log.warn(
                                "장소를 embedding 없이 저장합니다: tourContentId={}, name={}",
                                command.tourContentId(),
                                command.name()
                        );
                    }
                }
        );
    }
}
