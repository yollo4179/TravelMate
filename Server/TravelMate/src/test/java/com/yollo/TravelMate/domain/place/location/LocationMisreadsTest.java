package com.yollo.TravelMate.domain.place.location;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.yollo.TravelMate.domain.place.location.LocationQuery.Location;
import com.yollo.TravelMate.domain.place.location.LocationQuery.Range;

class LocationMisreadsTest {

    private static final Range NO_RANGE = new Range(null, null, null, null);
    private static final Location HERE = new Location(LocationType.CURRENT_LOCATION, null, null);
    private static final Location NOWHERE = new Location(LocationType.NONE, null, null);

    @ParameterizedTest
    @CsvSource({
            "도심, true", "시내, true", "도심 속, true", "번화가, true", "도심지, true",
            "도심공항터미널, false", "시내버스터미널, false", "서울도심등산관광센터, false", "종로, false", "도시건축전시관, false"
    })
    void aGenericWordAloneIsNotAnAnchor(
            String anchor,
            boolean generic
    ) {
        String message = anchor + "에서 밤하늘 별을 볼 수 있는 곳 있어?";
        for (var location : List.of(new Location(LocationType.NAMED_PLACE, anchor, null), new Location(LocationType.ADMIN_AREA, null, anchor))) {
            assertThat(corrected(message, location, NO_RANGE).location()).isEqualTo(generic ? NOWHERE : location);
        }
    }

    /** 가는 거리나 시간을 말하지 않은 차, 머물거나 걷는 데 쓰는 시간. */
    @ParameterizedTest
    @ValueSource(strings = {
            "차 가져갈 건데 주차 스트레스 없는 곳 있어?",
            "주차 편한 곳 알려줘",
            "차로 부모님 두 분 모시고 갈 만한 곳",
            "차 가져가서 두 시간 정도 놀 곳",
            "서너 시간쯤 길게 이어서 걸을 수 있는 코스 추천해줘.",
            "두세 시간 있어도 안 지루한 곳 알려줘",
            "한 시간 산책할 곳",
            "30분 정도 구경할 데 있어?"
    })
    void aCarOrTimeSpentThereIsNotALocation(String message) {
        for (TravelMode mode : new TravelMode[] {TravelMode.OTHER, TravelMode.WALK, null}) {
            var corrected = corrected(message, HERE, new Range(null, mode == TravelMode.WALK ? 180 : null, mode, null));
            assertThat(corrected.location()).isEqualTo(NOWHERE);
            assertThat(corrected.range()).isEqualTo(NO_RANGE);
            assertThat(corrected.semanticQuery()).isEqualTo("주차하기 편한 곳");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "차로 30분 안에 갈 만한 곳",
            "차로 10분 안에 갈 만한 전망 좋은 곳 알려줘.",
            "차로 한 시간 거리",
            "차로 5km 안에 있는 곳",
            "차 타고 이십 분이면 가는 곳",
            "걸어서 10분 안에 아이랑 갈 만한 곳",
            "걸어서 30분 산책 삼아 갈 곳",
            "30분 걸을 수 있는 거리에 있는 곳",
            "강남역에서 20분은 걸을 수 있어",
            "지하철로 갈 만한 곳",
            "내 근처 조용한 곳",
            "멀지 않은 데서 물 보면서 앉아 있을 곳 없어?"
    })
    void whatTheUserSaidAboutGettingThereStays(String message) {
        var range = new Range(null, null, TravelMode.OTHER, null);
        assertThat(corrected(message, HERE, range)).isEqualTo(query(HERE, range));
    }

    /** 지금 위치를 말하지 않았는데 지금 위치라고 답했을 때. 끄면 답을 그대로 둔다. */
    @ParameterizedTest
    @ValueSource(strings = {
            "신발 구경하면서 걸을 만한 거리 알려줘",
            "15분쯤 천천히 걸을 만한 산길",
            "마음이 답답해서 오래 걷고 싶어",
            "걸어서 구경하기 좋은 마을",
            "도보 답사하기 좋은 유적지",
            "두 시간 안에 다 둘러볼 수 있는 궁",
            "한 시간 걷고 나면 땀나는 길",
            "비 오는 날 갈 만한 곳"
    })
    void anImaginedCurrentLocationIsRemoved(String message) {
        var walking = new Range(null, 30, TravelMode.WALK, null);
        assertThat(corrected(message, HERE, walking).location()).isEqualTo(NOWHERE);
        assertThat(corrected(message, HERE, walking).range()).isEqualTo(NO_RANGE);
        var station = new Location(LocationType.NAMED_PLACE, "서울역", null);
        assertThat(corrected(message, station, NO_RANGE).location()).isEqualTo(station);
        assertThat(LocationMisreads.corrected("신발 구경하면서 걸을 만한 거리 알려줘", query(HERE, NO_RANGE), false).location()).isEqualTo(HERE);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "1.5km 안으로 찾아줘",
            "500미터 이내",
            "20분 안에 갈 수 있는 곳",
            "이 공원 말고 다른 데",
            "멀리 가지 않고 쉴 곳",
            "도보 5분 거리에 있는 절",
            "15분 정도 걸려서 갈 만한 곳",
            "지금 있는 곳에서 갈 데",
            "우리 집에서 산책 갈 곳"
    })
    void aSpokenCurrentLocationStays(String message) {
        assertThat(corrected(message, HERE, NO_RANGE).location()).isEqualTo(HERE);
    }

    /** 위치를 따로 말했으면 위치는 두고 이동 범위만 지운다. */
    @Test
    void theLocationTheUserNamedSurvives() {
        var station = new Location(LocationType.NAMED_PLACE, "서울역", null);
        var driving = new Range(null, null, TravelMode.OTHER, "근처");
        var near = new Range(null, null, null, "근처");
        assertThat(corrected("서울역 근처에 차 가져갈 건데 주차 되는 곳", station, driving)).isEqualTo(query(station, near));
        assertThat(corrected("내 근처에서 두 시간 산책할 곳", HERE, new Range(null, 120, TravelMode.WALK, "근처"))).isEqualTo(query(HERE, near));
    }

    private static LocationQuery corrected(
            String message,
            Location location,
            Range range
    ) {
        return LocationMisreads.corrected(message, query(location, range), true);
    }

    private static LocationQuery query(
            Location location,
            Range range
    ) {
        return new LocationQuery("주차하기 편한 곳", location, range, List.of());
    }
}
