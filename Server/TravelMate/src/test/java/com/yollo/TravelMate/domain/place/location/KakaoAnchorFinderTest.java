package com.yollo.TravelMate.domain.place.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.ResourceAccessException;

import com.yollo.TravelMate.domain.place.client.KakaoLocalApiClient;
import com.yollo.TravelMate.domain.place.data.response.KakaoPlaceResponseDto;
import com.yollo.TravelMate.domain.place.location.KakaoAnchorFinder.Candidate;
import com.yollo.TravelMate.domain.place.location.KakaoAnchorFinder.Choice;
import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;

/** 이름, 분류, 순서는 2026-12-26에 카카오를 실제로 불러 본 모양을 따랐다. 좌표와 도로명은 지어낸 값이다. */
class KakaoAnchorFinderTest {

    private static final String SUBWAY = "교통,수송 > 지하철,전철 > 수도권1호선";
    private static final String TRAIN = "교통,수송 > 기차,철도 > 기차역 > KTX정차역";
    private static final String EXIT = "교통,수송 > 지하철,전철 > 지하철출구";
    private static final String FOOD = "음식점 > 한식";
    private static final String CAFE = "음식점 > 카페 > 커피전문점 > 스타벅스";
    private static final String UNIVERSITY = "교육,학문 > 학교 > 대학교";
    private static final double METERS_PER_LATITUDE_DEGREE = 111_195;

    private final KakaoLocalApiClient kakao = mock(KakaoLocalApiClient.class);
    private final LegalDistrictRepository legalDistricts = mock(LegalDistrictRepository.class);
    private final KakaoAnchorFinder finder = new KakaoAnchorFinder(kakao, legalDistricts);

    @BeforeEach
    void onlySeoulIsCovered() {
        when(legalDistricts.findCodes(anyString(), isNull())).thenReturn(List.of());
        when(legalDistricts.findCodes(eq("서울"), isNull())).thenReturn(List.of("11110"));
    }

    @Test
    void 서울역은_식당이나_노선보다_역_하나로_정한다() {
        answers("서울역",
                place("1", "서울역", TRAIN, "서울 용산구", 0),
                place("2", "서울역 1호선", SUBWAY, "서울 중구", 100),
                place("3", "서울역 공항철도", SUBWAY, "서울 용산구", 400),
                place("4", "서울역", FOOD, "서울 중구", 50));

        assertThat(exactIds("서울역")).containsExactly("1");
    }

    @Test
    void 환승역은_하나로_묶고_이름만_같은_먼_역은_고르게_한다() {
        answers("홍대입구역",
                place("1", "홍대입구역 2호선", SUBWAY, "서울 마포구", 0),
                place("2", "홍대입구역 공항철도", SUBWAY, "서울 마포구", 200),
                place("3", "홍대입구역 경의중앙선", SUBWAY, "서울 마포구", 300));
        assertThat(exactIds("홍대입구역")).containsExactly("1");

        answers("신촌역",
                place("1", "신촌역 2호선", SUBWAY, "서울 마포구", 0),
                place("2", "신촌역 경의중앙선", SUBWAY, "서울 서대문구", 700));
        assertThat(exactIds("신촌역")).containsExactly("1", "2");
    }

    @Test
    void 출구를_말하면_그_출구를_쓴다() {
        answers("강남역 11번 출구",
                place("1", "강남역 2호선 11번출구", EXIT, "서울 강남구", 0),
                place("2", "강남역 2호선 1번출구", EXIT, "서울 강남구", 100));

        assertThat(exactIds("강남역 11번 출구")).containsExactly("1");
    }

    @Test
    void 줄여_말한_대학은_찾고_더_줄이면_확인받는다() {
        KakaoPlaceResponseDto[] results = {
                place("1", "이화여자대학교", UNIVERSITY, "서울 서대문구", 0),
                place("2", "이화여자대학교 후문", UNIVERSITY, "서울 서대문구", 500),
                place("3", "이대역 2호선", SUBWAY, "서울 마포구", 600)
        };
        answers("이화여대", results);
        answers("이대", results);
        answers("이대역", results);

        assertThat(exactIds("이화여대")).containsExactly("1");
        assertThat(exactIds("이대역")).containsExactly("3");
        assertThat(finder.find("이대", null).exact()).isFalse();
        assertThat(finder.choices(new KakaoAnchor("이대", null, null))).extracting(Choice::name).containsExactly("이화여자대학교", "이대역 2호선");
    }

    @Test
    void 서울_밖이면_멈추고_다른_지역의_같은_이름은_뺀다() {
        answers("부산역", place("1", "부산역", TRAIN, "부산 동구", 0));
        assertStops("부산역", LocationSearchStatus.OUTSIDE_COVERAGE);

        answers("시청역",
                place("1", "시청역 부산1호선", SUBWAY, "부산 연제구", 0),
                place("2", "시청역 1호선", SUBWAY, "서울 중구", 0));
        assertThat(exactIds("시청역")).containsExactly("2");
    }

    @Test
    void 여러_지점이면_이름과_구를_주고_말한_구로_좁힌다() {
        answers("스타벅스",
                place("1", "스타벅스 가나점", CAFE, "서울 종로구", 0),
                place("2", "스타벅스 다라점", CAFE, "서울 중구", 900),
                place("3", "스타벅스 마바점", CAFE, "제주특별자치도 제주시", 0));

        assertThat(finder.find("스타벅스", null).exact()).isFalse();
        assertThat(finder.choices(new KakaoAnchor("스타벅스", null, null)))
                .containsExactly(new Choice("1", "스타벅스 가나점", "종로"), new Choice("2", "스타벅스 다라점", "중"));
        assertThat(finder.choices(new KakaoAnchor("스타벅스", "종로구", null))).extracting(Choice::kakaoPlaceId).containsExactly("1");
    }

    @Test
    void 이름이_다른_결과만_오면_없는_곳이다() {
        answers("가나다라마역");
        assertStops("가나다라마역", LocationSearchStatus.PLACE_NOT_FOUND);
        answers("없는궁", place("1", "창경궁", "여행 > 관광,명소 > 고궁", "서울 종로구", 0));
        assertStops("없는궁", LocationSearchStatus.PLACE_NOT_FOUND);
    }

    @ParameterizedTest
    @ValueSource(strings = {"카페", "근처 카페", "가까운 공원", "지하철역", "역"})
    void 종류를_뜻하는_말로는_카카오를_부르지_않는다(String kind) {
        assertStops(kind, LocationSearchStatus.PLACE_NOT_FOUND);
        verifyNoInteractions(kakao);
    }

    @Test
    void 카카오가_실패하면_알리고_다시_찾을_때는_비워_둔다() {
        when(kakao.searchByKeyword("서울역")).thenThrow(new ResourceAccessException("timeout"));

        assertStops("서울역", LocationSearchStatus.LOCATION_LOOKUP_FAILED);
        assertThat(finder.center(new KakaoAnchor("서울역", null, "1"))).isEmpty();
        assertThat(finder.choices(new KakaoAnchor("서울역", null, null))).isEmpty();
    }

    private List<String> exactIds(String name) {
        var found = finder.find(name, null);
        assertThat(found.exact()).isTrue();
        return found.places().stream().map(Candidate::id).toList();
    }

    private void assertStops(
            String name,
            LocationSearchStatus status
    ) {
        assertThatThrownBy(() -> finder.find(name, null))
                .isInstanceOfSatisfying(LocationSearchStoppedException.class, stop -> assertThat(stop.status()).isEqualTo(status));
    }

    private void answers(
            String keyword,
            KakaoPlaceResponseDto... places
    ) {
        when(kakao.searchByKeyword(keyword)).thenReturn(Stream.of(places).toList());
    }

    private static KakaoPlaceResponseDto place(
            String id,
            String name,
            String category,
            String district,
            int metersNorth
    ) {
        return new KakaoPlaceResponseDto(name, 37.5 + metersNorth / METERS_PER_LATITUDE_DEGREE, 127.0, district + " 시험로 1", category, id);
    }
}
