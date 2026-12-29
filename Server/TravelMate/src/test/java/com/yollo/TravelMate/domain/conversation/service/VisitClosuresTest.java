package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest.HistoryMessage;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest.HistoryRole;
import com.yollo.TravelMate.domain.place.data.internal.PlaceClosure;
import com.yollo.TravelMate.domain.place.data.internal.PlaceClosure.Scope;
import com.yollo.TravelMate.domain.place.repository.PlaceClosureRepository;

class VisitClosuresTest {

    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    private static final long GWANGJIN_BRIDGE_8 = 34;
    private static final long NAMSAN_TOWER = 1112;
    private static final long BANPO_FOUNTAIN = 1156;
    private static final long WATER_LIGHT_SQUARE = 1269;
    private static final long YEOUIDO_PARK = 290;
    private static final long BOTANIC_LAKE_PARK = 1224;

    private final PlaceClosureRepository repository = mock(PlaceClosureRepository.class);

    @BeforeEach
    void setUp() {
        when(repository.findAll()).thenReturn(List.of(
                yearly(GWANGJIN_BRIDGE_8, "2026-12-01", "2028-02-29"),
                once(NAMSAN_TOWER, "2027-01-01", "2027-03-31"),
                yearly(BANPO_FOUNTAIN, "2026-11-01", "2027-03-14"),
                yearly(BANPO_FOUNTAIN, "2026-11-01", "2027-03-31"),
                yearly(WATER_LIGHT_SQUARE, "2026-11-01", "2027-03-31"),
                facility(YEOUIDO_PARK, "물빛광장 분수", "분수|물빛광장", "2026-11-01", "2027-03-31"),
                facility(YEOUIDO_PARK, "수상분수", "수상\\s*분수", "2026-11-01", "2027-04-30"),
                new PlaceClosure(BOTANIC_LAKE_PARK, Scope.FACILITY, "물놀이터", Pattern.compile("물놀이"), LocalDate.parse("2026-08-31"), null, false)
        ));
    }

    @ParameterizedTest
    @CsvSource({
            "2026-12-27, 34 1156 1269",
            "2027-02-01, 34 1112 1156 1269",
            "2026-12-31, 34 1156 1269",
            "2027-01-01, 34 1112 1156 1269",
            "2026-10-31, ''",
            "2026-11-01, 1156 1269",
            "2026-11-30, 1156 1269",
            "2026-12-01, 34 1156 1269",
            "2027-02-28, 34 1112 1156 1269",
            "2028-02-29, 34 1156 1269",
            "2027-03-01, 1112 1156 1269",
            // 반포대교 분수는 한 안내가 3월 15일부터, 다른 안내가 4월부터 가동한다고 적었다.
            "2027-03-15, 1112 1156 1269",
            "2027-03-31, 1112 1156 1269",
            "2027-04-01, ''",
            // 남산서울타워는 해마다 닫는 것이 아니다.
            "2028-02-01, 34 1156 1269"
    })
    void aPlaceClosedOnTheDayIsLeftOut(
            String today,
            String expected
    ) {
        assertThat(on(today, "분위기 좋은 곳 추천해줘").placeIds()).isEqualTo(ids(expected));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "2027년 2월 1일에 갈 만한 전망대 | 34 1112 1156 1269",
            "4월 5일에 분수 보러 갈래         | ''",
            "내년 2월에 갈 곳                 | 34 1112 1156 1269",
            // 3월에는 하루라도 여는 날이 있으면 남긴다. 광진교 8번가는 3월에 연다.
            "3월에 갈 곳                      | 1112 1156 1269",
            "봄에 갈 곳                       | ''",
            "오늘 말고 다음 주 금요일에 갈 곳 | 34 1112 1156 1269",
            "이번 주말에 갈 곳                | 34 1156 1269",
            "지난 4월에 갔던 데 말고 다른 곳  | 34 1156 1269",
            "2월 30일에 갈 곳                 | 34 1112 1156 1269"
    })
    void theDayTheUserSaysComesBeforeToday(
            String message,
            String expected
    ) {
        assertThat(on("2026-12-27", message).placeIds()).isEqualTo(ids(expected));
    }

    @Test
    void theDaySaidEarlierIsKeptInAFollowUp() {
        var request = new ConversationRequest("더 조용한 데로", null, List.of(
                new HistoryMessage(HistoryRole.USER, "5월 3일에 갈 곳"),
                new HistoryMessage(HistoryRole.USER, "아니다 2027년 2월 1일에 갈래"),
                new HistoryMessage(HistoryRole.ASSISTANT, "4월에 가면 더 좋아.")
        ));
        assertThat(closures("2026-12-27").execute(request).placeIds()).contains(NAMSAN_TOWER);
    }

    @Test
    void onlySentencesAboutAStoppedFacilityAreUnusable() {
        var closed = on("2026-12-27", "산책할 곳");
        assertThat(closed.placeIds()).doesNotContain(YEOUIDO_PARK, BOTANIC_LAKE_PARK);
        assertThat(closed.sentences().get(YEOUIDO_PARK).matcher("밤에 물빛광장이 예쁘다.").find()).isTrue();
        assertThat(closed.sentences().get(YEOUIDO_PARK).matcher("강을 보며 걷기 좋다.").find()).isFalse();
        assertThat(closed.sentences().get(BOTANIC_LAKE_PARK).matcher("물놀이터가 있다.").find()).isTrue();

        var april = on("2027-04-10", "산책할 곳").sentences().get(YEOUIDO_PARK);
        assertThat(april.matcher("밤에 물빛광장이 예쁘다.").find()).isFalse();
        assertThat(april.matcher("수상 분수가 있다.").find()).isTrue();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", textBlock = """
            2026-12-27, 2027년 1~3월은 운영하지 않아요.
            2026-11-02, 2027년 1~3월은 운영하지 않아요.
            2026-11-01, -
            2026-12-31, 2027년 1~3월은 운영하지 않아요.
            2027-01-01, -
            2027-04-10, -
            """)
    void aPlaceThatClosesWithinSixtyDaysIsAnnouncedButStillShown(
            String today,
            String expected
    ) {
        assertThat(on(today, "5월 3일에 갈 전망대").notices().get(NAMSAN_TOWER)).isEqualTo(expected);
        assertThat(on(today, "5월 3일에 갈 전망대").placeIds()).doesNotContain(NAMSAN_TOWER);
    }

    /** 해마다 닫는 곳은 다음에 오는 해의 날짜로, 안내가 둘이면 하나라도 닫는다고 한 날까지 알린다. */
    @Test
    void yearlyClosuresAreAnnouncedWithTheComingDates() {
        assertThat(on("2026-10-20", "산책할 곳").notices()).containsExactlyInAnyOrderEntriesOf(Map.of(
                GWANGJIN_BRIDGE_8, "2026년 12월~2027년 2월은 운영하지 않아요.",
                BANPO_FOUNTAIN, "2026년 11월~2027년 3월은 운영하지 않아요.",
                WATER_LIGHT_SQUARE, "2026년 11월~2027년 3월은 운영하지 않아요."
        ));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", textBlock = """
            2027-01-05, 2027-03-14, 2027년 1월 5일~3월 14일은 운영하지 않아요.
            2027-01-05, 2027-01-05, 2027년 1월 5일은 운영하지 않아요.
            2027-01-01, 2027-01-31, 2027년 1월은 운영하지 않아요.
            2027-01-01, -,          2027년 1월 1일부터 운영하지 않아요.
            2026-12-30, 2027-01-02, 2026년 12월 30일~2027년 1월 2일은 운영하지 않아요.
            """)
    void theNoticeSaysTheExactPeriod(
            LocalDate from,
            LocalDate to,
            String expected
    ) {
        assertThat(ClosingNotice.text(new PlaceClosure.Period(from, to))).isEqualTo(expected);
    }

    @Test
    void separateClosuresAreNotJoinedIntoOne() {
        var sources = List.of(once(NAMSAN_TOWER, "2027-02-10", "2027-02-12"), once(NAMSAN_TOWER, "2027-01-05", "2027-01-07"));
        assertThat(ClosingNotice.of(sources, LocalDate.parse("2026-12-27"))).contains("2027년 1월 5일~1월 7일은 운영하지 않아요.");
    }

    /** 서버 시계가 UTC여도 한국 날짜로 본다. 한국은 이미 1월 1일이다. */
    @Test
    void todayIsTheDateInKorea() {
        var instant = ZonedDateTime.of(LocalDate.of(2026, 12, 31), LocalTime.of(15, 30), ZoneOffset.UTC).toInstant();
        var closed = new VisitClosures(repository, Clock.fixed(instant, KOREA)).execute(new ConversationRequest("전망 좋은 곳", null, List.of()));
        assertThat(closed.placeIds()).contains(NAMSAN_TOWER);
    }

    private VisitClosures.Closed on(
            String today,
            String message
    ) {
        return closures(today).execute(new ConversationRequest(message, null, List.of()));
    }

    private VisitClosures closures(String today) {
        return new VisitClosures(repository, Clock.fixed(LocalDate.parse(today).atTime(9, 0).atZone(KOREA).toInstant(), KOREA));
    }

    private static List<Long> ids(String text) {
        return Arrays.stream(text.split(" ")).filter(id -> !id.isEmpty()).map(Long::valueOf).toList();
    }

    private static PlaceClosure yearly(
            long placeId,
            String from,
            String to
    ) {
        return new PlaceClosure(placeId, Scope.WHOLE, "전체", null, LocalDate.parse(from), LocalDate.parse(to), true);
    }

    private static PlaceClosure once(
            long placeId,
            String from,
            String to
    ) {
        return new PlaceClosure(placeId, Scope.WHOLE, "전체", null, LocalDate.parse(from), LocalDate.parse(to), false);
    }

    private static PlaceClosure facility(
            long placeId,
            String name,
            String pattern,
            String from,
            String to
    ) {
        return new PlaceClosure(placeId, Scope.FACILITY, name, Pattern.compile(pattern), LocalDate.parse(from), LocalDate.parse(to), true);
    }
}
