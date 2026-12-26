package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.AppliedLocation;
import com.yollo.TravelMate.domain.place.location.LocationSearchStatus;
import com.yollo.TravelMate.domain.place.location.LocationType;

class AppliedConditionsTest {

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            // LLM이 적은 조건, 판정에 남는 조건
            "창경궁에서 1km 안, -",
            "창경궁에서 1km 안에, -",
            "1km 안에 걸을 곳, 걸을 곳",
            "창경궁 근처, -",
            "1km 이내에 위치함, -",
            "창경궁과 가까움, -",
            "창경궁에서 1.5 km 안에 걸을 곳, 걸을 곳",
            "창경궁에서 걸어서 10분 안, -",
            "걷기 좋음, 걷기 좋음",
            "창경궁처럼 한적함, 창경궁처럼 한적함",
            "높이 100m가 넘는 산, 높이 100m가 넘는 산",
            "30분 안에 둘러볼 수 있음, 30분 안에 둘러볼 수 있음",
            "건물 안에 앉을 곳이 있음, 건물 안에 앉을 곳이 있음"
    })
    void onlyDistanceAndAreaAreTakenOut(
            String condition,
            String remaining
    ) {
        var applied = AppliedConditions.of(null, guide(LocationType.NAMED_PLACE, "창경궁", 1000, null));
        assertThat(applied.withoutApplied(condition).orElse(null)).isEqualTo(remaining);
    }

    @Test
    void theAreaSpokenOrPickedInTheAppIsAlreadyChecked() {
        var spoken = AppliedConditions.of(null, guide(LocationType.ADMIN_AREA, "종로", null, null));
        assertThat(spoken.labels()).containsExactly("종로 안");
        assertThat(spoken.withoutApplied("종로구에 위치")).isEmpty();
        assertThat(spoken.withoutApplied("부모님과 함께 가기 좋음")).contains("부모님과 함께 가기 좋음");

        var picked = AppliedConditions.of(new PlaceSearchContext("서울", "마포", null, List.of(), null), null);
        assertThat(picked.labels()).containsExactly("서울 마포 안");
        assertThat(picked.withoutApplied("서울 마포 지역")).isEmpty();
    }

    @Test
    void theLabelSaysTheRangeTheWayTheUserDid() {
        assertThat(AppliedConditions.of(null, guide(LocationType.CURRENT_LOCATION, "현재 위치", 670, 10)).labels())
                .containsExactly("현재 위치에서 걸어서 10분 안");
        var here = AppliedConditions.of(null, guide(LocationType.CURRENT_LOCATION, "현재 위치", 1000, null));
        assertThat(here.withoutApplied("내 근처에서 조용히 쉴 곳")).contains("조용히 쉴 곳");
        assertThat(here.withoutApplied("실내 근처 산책로")).contains("실내 근처 산책로");
        var sameName = AppliedConditions.of(null, guide(LocationType.SELECTED_PLACE, "미타사(성동)", 1500, null));
        assertThat(sameName.labels()).containsExactly("미타사(성동)에서 1.5km 안");
        assertThat(sameName.withoutApplied("미타사 근처")).isEmpty();
    }

    @Test
    void nothingIsTakenOutWhenTheCodeCheckedNothing() {
        assertThat(AppliedConditions.of(null, null).withoutApplied("가까운 곳")).contains("가까운 곳");
    }

    private static LocationGuide guide(
            LocationType type,
            String label,
            Integer radiusMeters,
            Integer walkMinutes
    ) {
        return new LocationGuide(LocationSearchStatus.OK, new AppliedLocation(type, label, radiusMeters, walkMinutes), List.of(), null, null);
    }
}
