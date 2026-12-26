package com.yollo.TravelMate.domain.place.repository;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.yollo.TravelMate.domain.place.data.internal.LegalDistrict;
import com.yollo.TravelMate.domain.place.enums.LegalDistrictNameKind;

import lombok.RequiredArgsConstructor;

/** 법정동 코드표와, 사람이 말하는 지역 이름을 코드로 잇는 표. */
@Repository
@RequiredArgsConstructor
public class LegalDistrictRepository {

    private final JdbcTemplate jdbc;

    /** 코드표를 받은 대로 맞춘다. 사라진 코드는 이미 저장된 장소가 가리킬 수 있어 지우지 않는다. */
    @Transactional
    public void saveAll(List<LegalDistrict> districts) {
        districts.forEach(this::save);
    }

    private void save(LegalDistrict district) {
        jdbc.update("""
                        INSERT INTO legal_districts (code, region_code, district_code, region_name, district_name)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (code) DO UPDATE SET
                            region_name = EXCLUDED.region_name, district_name = EXCLUDED.district_name, synced_at = now()
                        """,
                district.code(),
                district.regionCode(),
                district.districtCode(),
                district.regionName(),
                district.districtName()
        );
        String regionName = LegalDistrict.shortRegionName(district.regionName());
        String districtName = LegalDistrict.shortDistrictName(district.districtName());
        // 같은 코드의 이름이 바뀌면(인천 서구 → 서해구) 옛 이름으로도 계속 찾을 수 있게 남긴다.
        jdbc.update("""
                        UPDATE legal_district_names SET kind = ?
                        WHERE code = ? AND kind = ? AND (region_name, district_name) <> (?, ?)
                        """,
                LegalDistrictNameKind.FORMER.name(),
                district.code(),
                LegalDistrictNameKind.SHORT.name(),
                regionName,
                districtName
        );
        jdbc.update("""
                        INSERT INTO legal_district_names (region_name, district_name, code, kind) VALUES (?, ?, ?, ?)
                        ON CONFLICT (region_name, district_name, code) DO UPDATE SET kind = EXCLUDED.kind
                        """,
                regionName,
                districtName,
                district.code(),
                LegalDistrictNameKind.SHORT.name()
        );
    }

    /** 코드표를 받아 둔 시도 코드. 수집 지역을 지정하지 않으면 이 지역들만 수집한다. */
    public List<String> regionCodes() {
        return jdbc.queryForList("SELECT DISTINCT region_code FROM legal_districts ORDER BY region_code", String.class);
    }

    /** 지금 이름과 옛 이름을 가리지 않고 찾는다. 둘 중 하나만 말했으면 나머지는 null이다. */
    public List<String> findCodes(
            String regionName,
            String districtName
    ) {
        return jdbc.queryForList("""
                        SELECT DISTINCT code FROM legal_district_names
                        WHERE (?::text IS NULL OR region_name = ?) AND (?::text IS NULL OR district_name = ?)
                        ORDER BY code
                        """,
                String.class,
                regionName,
                regionName,
                districtName,
                districtName
        );
    }
}
