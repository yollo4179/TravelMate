package com.yollo.TravelMate.domain.place.data.result;

import java.util.List;
import java.util.Map;
import com.yollo.TravelMate.domain.place.data.internal.Sido;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** A district LiLi heard is matched to places.city, which stores the short form (종로, 중). */
class PlaceCoverageDistrictTest {
    private final PlaceCoverage coverage = new PlaceCoverage(List.of(Sido.SEOUL, Sido.BUSAN), List.of("관광지"),
            Map.of(Sido.SEOUL, List.of("종로", "중"), Sido.BUSAN, List.of("해운대", "중")));

    @Test
    void theDistrictIsFoundWithOrWithoutItsSuffix() {
        var expected = new PlaceCoverage.District(Sido.SEOUL, "종로");
        assertEquals(expected, coverage.district(null, "종로").orElseThrow());
        assertEquals(expected, coverage.district(null, " 종로구 ").orElseThrow());
    }

    // 중구 exists in both cities; without the region it could be either, so nothing is checked.
    @Test
    void aNameSharedByTwoRegionsNeedsTheRegion() {
        assertTrue(coverage.district(null, "중구").isEmpty());
        assertEquals(new PlaceCoverage.District(Sido.BUSAN, "중"), coverage.district(Sido.BUSAN, "중구").orElseThrow());
    }

    @Test
    void aOneLetterDistrictIsSpokenWithItsSuffix() {
        assertEquals("중구", PlaceCoverage.District.spoken("중"));
        assertEquals("송파", PlaceCoverage.District.spoken("송파"));
        assertEquals("중구", PlaceCoverage.District.label("중"));
        assertEquals("종로구", PlaceCoverage.District.label("종로"));
        assertEquals("종로구", PlaceCoverage.District.label("종로구"));
    }

    @Test
    void aPlaceNameOrADistrictOfAnotherRegionIsNotADistrict() {
        assertTrue(coverage.district(null, "경복궁").isEmpty());
        assertTrue(coverage.district(Sido.SEOUL, "해운대").isEmpty(), "해운대 is in Busan, not in the region LiLi named");
        assertTrue(coverage.district(null, null).isEmpty());
    }
}
