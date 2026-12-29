package com.yollo.TravelMate.domain.place.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import com.yollo.TravelMate.domain.place.data.internal.AnchorPlace;
import com.yollo.TravelMate.domain.place.data.internal.LegalDistrict;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.data.internal.PlaceClosure;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

/** 임시 스키마에 마이그레이션을 적용해 검사하고 되돌린다. PLACE_TEST_JDBC_URL(사용자·비밀번호 포함)이 있을 때만 돈다. */
@EnabledIfEnvironmentVariable(named = "PLACE_TEST_JDBC_URL", matches = "jdbc:postgresql:.+")
class PlaceRepositoriesPostgresTest {

    private Connection connection;
    private JdbcTemplate jdbc;
    private LegalDistrictRepository districts;

    @BeforeEach
    void setUp() throws Exception {
        connection = DriverManager.getConnection(System.getenv("PLACE_TEST_JDBC_URL"));
        connection.setAutoCommit(false);
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        districts = new LegalDistrictRepository(jdbc);
        String migration = Files.readString(Path.of("../../Docker/migrations/20261226_place_districts_and_status.sql"))
                .replace("BEGIN;\n\n", "")
                .replace("COMMIT;", "");
        jdbc.execute("CREATE SCHEMA place_repository_test; SET LOCAL search_path = place_repository_test;"
                + " CREATE TABLE places (id BIGINT PRIMARY KEY, tour_content_id TEXT);" + migration);
    }

    @AfterEach
    void rollBack() throws SQLException {
        connection.rollback();
        connection.close();
    }

    @Test
    void currentNamesComeFromTheCodeTable() {
        districts.saveAll(List.of(
                new LegalDistrict("11", "110", "서울특별시", "종로구"),
                new LegalDistrict("11", "140", "서울특별시", "중구")
        ));
        assertEquals(List.of("11110"), districts.findCodes("서울", "종로"));
        assertEquals(List.of("11110", "11140"), districts.findCodes("서울", null));
        assertEquals(List.of("11140"), districts.findCodes(null, "중"));
        assertEquals(List.of(), districts.findCodes("부산", null));
        assertEquals(List.of("11"), districts.regionCodes());
    }

    @Test
    void mergedContentIdCountsAsAnExistingPlace() {
        jdbc.update("INSERT INTO places (id, tour_content_id) VALUES (371, '3424542')");
        jdbc.update("INSERT INTO place_merged_contents VALUES ('3013272', 371, '무계원')");
        var catalog = new PlaceCatalogRepository(jdbc);
        assertTrue(catalog.existsByTourContentId("3424542"));
        assertTrue(catalog.existsByTourContentId("3013272"));
        assertFalse(catalog.existsByTourContentId("1"));
    }

    @Test
    void anchorIsFoundByExactNameThenAliasAndNeverFromInactivePlaces() {
        addAnchorPlaces();
        jdbc.update("""
                INSERT INTO place_alias (place_id, alias, normalized_alias, type, source) VALUES
                    (1, '별칭', '별칭', 'ALT_NAME', '시험'), (2, '별칭', '별칭', 'BASE_NAME', '시험'), (3, '시험궁', '시험궁', 'ALT_NAME', '시험')
                """);
        var anchors = new AnchorPlaceRepository(jdbc);
        assertEquals(List.of(1L), ids(anchors.findByName(" 시험 궁 ")));
        assertEquals(List.of(2L), ids(anchors.findByName("별칭")));
        assertEquals(List.of(3L, 4L), ids(anchors.findByName("ｄｄｐ")));
        assertEquals(List.of(), anchors.findByName("시험"));
        assertEquals(List.of(), anchors.findByName("닫힌 곳"));
        assertTrue(anchors.findById(5).isEmpty());
    }

    @Test
    void candidateCountUsesTheSameRulesAsTheSearchServer() {
        addAnchorPlaces();
        var anchors = new AnchorPlaceRepository(jdbc);
        var center = GeoPoint.of(37.5, 127.0);
        assertEquals(3, anchors.countCandidates(center, 1000, List.of(), List.of()));
        assertEquals(4, anchors.countCandidates(center, 1200, List.of(), List.of()));
        assertEquals(1, anchors.countCandidates(center, 1000, List.of(), List.of(1L)));
        assertEquals(1, anchors.countCandidates(center, 1000, List.of("11140"), List.of()));
        assertEquals(4, anchors.countCandidates(null, 0, List.of(), List.of()));
    }

    @Test
    void cardHasTheOriginalIntroductionAndOnlyAConfirmedVisitCondition() throws Exception {
        addAnchorPlaces();
        jdbc.execute(Files.readString(Path.of("../../Docker/migrations/20261226b_place_visit_conditions.sql")));
        jdbc.execute(Files.readString(Path.of("../../Docker/migrations/20261226c_place_corrections.sql")));
        jdbc.execute("ALTER TABLE places ADD category TEXT, ADD source_category TEXT, ADD description TEXT");
        jdbc.update("UPDATE places SET category = '관광지', source_category = '고궁', description = '관광지. 고궁. 조선의 궁이다.' WHERE id IN (1, 3)");
        jdbc.update("INSERT INTO place_visit_conditions VALUES (1, 'RESERVATION_REQUIRED', '예약제', '운영자', 'https://example.test', '2026-12-26')");

        jdbc.update("UPDATE places SET description = '작은 영화관이다. 위치는 옛 동네다.' WHERE id = 4");
        jdbc.update("INSERT INTO place_corrections (place_id, field, old_value, source) VALUES (4, 'outdated_sentence', '위치는 옛 동네다.', '공식'), (3, 'city', '옛 구', '공식')");

        var cards = new PlaceCardRepository(jdbc).findByIds(List.of(1L, 3L, 4L, 999L));

        assertEquals(new PlaceCard(1, "고궁", "조선의 궁이다.", new PlaceCard.VisitCondition(
                PlaceCard.Type.RESERVATION_REQUIRED, "예약제", "운영자", "https://example.test"), null), cards.get(1L));
        assertEquals(new PlaceCard(3, "고궁", "조선의 궁이다.", null, null), cards.get(3L));
        assertEquals(new PlaceCard(4, null, "작은 영화관이다.", null, "위치는 옛 동네다."), cards.get(4L));
        assertEquals(3, cards.size());
    }

    @Test
    void closuresKeepOpenEndsAndOnlyFacilitiesHaveASentenceRule() throws Exception {
        addAnchorPlaces();
        jdbc.execute(Files.readString(Path.of("../../Docker/migrations/20261227_place_closures.sql")));
        jdbc.update("""
                INSERT INTO place_closures VALUES
                    (1, 'WHOLE', '전체', NULL, '2026-12-01', '2028-02-29', true, 'https://example.test', '2026-12-26'),
                    (3, 'FACILITY', '분수', '바닥\\s*분수', NULL, NULL, false, 'https://example.test', '2026-12-26')
                """);

        var closures = new PlaceClosureRepository(jdbc).findAll();

        assertEquals(new PlaceClosure(1, PlaceClosure.Scope.WHOLE, "전체", null, LocalDate.of(2026, 12, 1), LocalDate.of(2028, 2, 29), true), closures.get(0));
        assertNull(closures.get(1).startsOn());
        assertNull(closures.get(1).endsOn());
        assertTrue(closures.get(1).sentencePattern().matcher("바닥 분수가 있다.").find());
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO place_closures VALUES (4, 'WHOLE', '전체', NULL, '2026-12-01', NULL, true, 'https://example.test', '2026-12-26')"));
    }

    /** 1과 하위 장소 2는 기준점, 3은 약 900m, 4는 약 1,100m, 5는 비활성. */
    private void addAnchorPlaces() {
        districts.saveAll(List.of(
                new LegalDistrict("11", "110", "서울특별시", "종로구"),
                new LegalDistrict("11", "140", "서울특별시", "중구")
        ));
        jdbc.execute("ALTER TABLE places ADD name TEXT, ADD city TEXT, ADD latitude FLOAT8, ADD longitude FLOAT8");
        jdbc.update("""
                INSERT INTO places (id, name, city, latitude, longitude, parent_place_id, legal_district_code, status) VALUES
                    (1, '시험궁', '종로', 37.5, 127.0, NULL, '11110', 'ACTIVE'),
                    (2, '시험궁 정문', '종로', 37.5, 127.0, 1, '11110', 'ACTIVE'),
                    (3, 'DDP', '중', 37.5081, 127.0, NULL, '11140', 'ACTIVE'),
                    (4, 'D D P', '종로', 37.5099, 127.0, NULL, '11110', 'ACTIVE'),
                    (5, '닫힌 곳', '종로', 37.5, 127.0, NULL, '11110', 'INACTIVE')
                """);
    }

    private static List<Long> ids(List<AnchorPlace> places) {
        return places.stream().map(AnchorPlace::id).toList();
    }

    @Test
    void renamedDistrictIsStillFoundByItsFormerName() {
        districts.saveAll(List.of(new LegalDistrict("28", "275", "인천광역시", "서구")));
        districts.saveAll(List.of(new LegalDistrict("28", "275", "인천광역시", "서해구")));
        assertEquals(List.of("28275"), districts.findCodes("인천", "서"));
        assertEquals(List.of("28275"), districts.findCodes("인천", "서해"));
    }

    @Test
    void mergedRegionsAndSplitDistrictsAreFoundByFormerNames() {
        districts.saveAll(List.of(
                new LegalDistrict("12", "110", "전남광주통합특별시", "목포시"),
                new LegalDistrict("12", "210", "전남광주통합특별시", "동구"),
                new LegalDistrict("28", "125", "인천광역시", "제물포구"),
                new LegalDistrict("28", "155", "인천광역시", "영종구")
        ));
        jdbc.update("""
                INSERT INTO legal_district_names (region_name, district_name, code, kind) VALUES
                    ('전남', '목포', '12110', 'FORMER'), ('광주', '동', '12210', 'FORMER'),
                    ('인천', '중', '28125', 'FORMER'), ('인천', '중', '28155', 'FORMER')
                """);
        assertEquals(List.of("12210"), districts.findCodes("광주", null));
        assertEquals(List.of("12110"), districts.findCodes("전남", null));
        assertEquals(List.of("28125", "28155"), districts.findCodes("인천", "중"));
    }
}
