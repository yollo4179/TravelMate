package com.yollo.TravelMate.domain.place.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.stream.LongStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.DefaultResourceLoader;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.domain.place.client.PlaceSearchTransport;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.data.internal.AnchorPlace;
import com.yollo.TravelMate.domain.place.data.result.PlaceResult;
import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;
import com.yollo.TravelMate.domain.place.location.KakaoAnchorFinder.Candidate;
import com.yollo.TravelMate.domain.place.location.KakaoAnchorFinder.Found;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.Expansion;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.PlaceChoice;
import com.yollo.TravelMate.domain.place.repository.AnchorPlaceRepository;
import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;
import com.yollo.TravelMate.domain.plan.data.request.PlanContext;
import com.yollo.TravelMate.domain.route.client.WalkTimeClient;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

/** LLM은 mock으로 대신한다. 반경 999m·1,001m, 범위 밖의 비슷한 장소, 전체 100위 장소는 검색 서버의 test_place_filter_postgres.py가 실제 PostGIS로 검사한다. */
class LocationSearchServiceTest {

    private static final String REGION = "서울";
    private static final GeoPoint HERE = GeoPoint.of(37.5663, 126.9779);
    private static final double METERS_PER_LATITUDE_DEGREE = 111_195;
    private static final Candidate STATION = new Candidate("11", "시험역 1호선", "중", GeoPoint.of(37.51, 127.01));
    private static final AnchorPlace PALACE = new AnchorPlace(7, "시험궁", "종로", 37.5789, 126.9964);

    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final AnchorPlaceRepository places = mock(AnchorPlaceRepository.class);
    private final LegalDistrictRepository legalDistricts = mock(LegalDistrictRepository.class);
    private final PlaceSemanticSearchClient searchClient = mock(PlaceSemanticSearchClient.class);
    private final WalkTimeClient walkTimes = mock(WalkTimeClient.class);
    private final KakaoAnchorFinder kakao = mock(KakaoAnchorFinder.class);
    private final LocationSearchService service = service(PlaceSearchTransport.Kind.GRPC);

    @BeforeEach
    void setUp() {
        when(legalDistricts.findCodes(any(), any())).thenReturn(List.of("11110"));
    }

    @Test
    void 내_근처인데_좌표가_없으면_검색하지_않는다() {
        spoken("CURRENT_LOCATION", null, null, null, null, null, "근처");

        assertThat(service.execute(request(null, null)).status()).isEqualTo(LocationSearchStatus.NEED_LOCATION);
        verifyNoInteractions(searchClient);
    }

    @Test
    void 차로_말한_범위는_도보로_바꾸지_않는다() {
        spoken("CURRENT_LOCATION", null, null, null, null, "OTHER", null);

        assertThat(service.execute(request(HERE, null)).status()).isEqualTo(LocationSearchStatus.UNSUPPORTED_TRAVEL_MODE);
        verifyNoInteractions(searchClient);
    }

    @Test
    void 위도와_경도를_바꾸면_요청을_만들_수_없다() {
        assertThatThrownBy(() -> GeoPoint.of(126.9779, 37.5663)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void 같은_이름이_둘이면_고르지_않고_후보를_주고_구를_말하면_좁힌다() {
        AnchorPlace sameName = new AnchorPlace(8, "시험궁", "강북", 37.6, 127.0);
        when(places.findByName("시험궁")).thenReturn(List.of(PALACE, sameName));
        spoken("NAMED_PLACE", "시험궁", null, null, null, null, null);

        LocationSearchResponse ambiguous = service.execute(request(null, null));

        assertThat(ambiguous.status()).isEqualTo(LocationSearchStatus.AMBIGUOUS_PLACE);
        assertThat(ambiguous.ambiguousPlaces()).containsExactly(new PlaceChoice(7, "시험궁", "종로"), new PlaceChoice(8, "시험궁", "강북"));
        verifyNoInteractions(searchClient);

        spoken("NAMED_PLACE", "시험궁", "강북구", null, null, null, null);
        service.execute(request(null, null));
        assertThat(searchedCenter()).isEqualTo(new PlanContext.Coordinate(37.6, 127.0));
    }

    @Test
    void 같은_이름_가운데_앱에서_고른_곳이_기준이_된다() {
        when(places.findByName("시험궁")).thenReturn(List.of(PALACE, new AnchorPlace(8, "시험궁", "강북", 37.6, 127.0)));
        spoken("NAMED_PLACE", "시험궁", null, null, null, null, null);

        assertThat(service.execute(request(null, 99L)).status()).isEqualTo(LocationSearchStatus.AMBIGUOUS_PLACE);
        service.execute(request(null, 8L));
        assertThat(searchedCenter()).isEqualTo(new PlanContext.Coordinate(37.6, 127.0));
    }

    @Test
    void 사용자가_고른_넓은_반경과_앱의_필터를_말한_범위에_적용한다() {
        spoken("CURRENT_LOCATION", null, null, null, 10, "WALK", null);

        LocationSearchResponse response = service.execute(LocationSearchRequest.builder()
                .message("시험 질문").region(REGION).city("종로").category("관광지").excludePlaceIds(List.of(5L))
                .currentLocation(HERE).radiusMeters(2000).resultCount(5).build());

        verify(searchClient).search(anyString(), eq(REGION), eq("종로"), eq("관광지"), eq(5), any(), any(), eq(List.of(5L)));
        assertThat(response.appliedLocation().radiusMeters()).isEqualTo(2000);
        assertThat(response.appliedLocation().walkMinutes()).isNull();
    }

    @Test
    void 현재_위치에서는_좌표를_URL로_받는_길찾기를_부르지_않는다() {
        returned(100, 600);
        spoken("CURRENT_LOCATION", null, null, null, 10, "WALK", null);

        LocationSearchResponse response = service.execute(request(HERE, null));

        verifyNoInteractions(walkTimes);
        assertThat(response.results()).extracting(LocationSearchResponse.Item::distanceMeters).containsExactly(100);
    }

    @Test
    void 없는_이름은_비슷한_장소로_바꾸지_않는다() {
        when(kakao.find(any(), any())).thenThrow(new LocationSearchStoppedException(LocationSearchStatus.PLACE_NOT_FOUND));
        spoken("NAMED_PLACE", "없는 곳", null, null, null, null, null);

        assertThat(service.execute(request(null, null)).status()).isEqualTo(LocationSearchStatus.PLACE_NOT_FOUND);
        verifyNoInteractions(searchClient);
    }

    @Test
    void 기준_장소와_빼_달라는_장소를_검색에서_뺀다() {
        when(places.findByName("시험궁")).thenReturn(List.of(PALACE));
        when(places.findByName("시험공원")).thenReturn(List.of(new AnchorPlace(9, "시험공원", "종로", 37.57, 126.99)));
        answer(json("NAMED_PLACE", "시험궁", null, 2000, null, null, null).replace("\"exclude_place_names\":[]", "\"exclude_place_names\":[\"시험공원\"]"));

        // 현재 위치가 있어도 말한 장소가 기준이다.
        LocationSearchResponse response = service.execute(request(HERE, null));

        verify(searchClient).search(anyString(), eq(REGION), any(), any(), anyInt(), any(), any(), eq(List.of(7L, 9L)));
        assertThat(searchedCenter()).isEqualTo(new PlanContext.Coordinate(PALACE.latitude(), PALACE.longitude()));
        assertThat(response.status()).isEqualTo(LocationSearchStatus.NO_RESULTS);
        assertThat(response.appliedLocation().radiusMeters()).isEqualTo(2000);
    }

    /** 결과가 많아도 조건이 확인된 곳은 모자랄 수 있다. 넓히기를 물을지는 판정한 뒤에 정한다. */
    @Test
    void 결과가_충분해도_넓힐_수_있는_반경을_알려준다() {
        returned(100, 200, 300, 400);
        when(places.countCandidates(any(), eq(1000.0), any(), any())).thenReturn(4L);
        when(places.countCandidates(any(), eq(2000.0), any(), any())).thenReturn(11L);
        spoken("CURRENT_LOCATION", null, null, null, null, null, "근처");

        assertThat(service.execute(request(HERE, null)).suggestedExpansion()).isEqualTo(new Expansion(2000, 11));
    }

    @Test
    void 결과가_모자라면_있는_만큼_주고_한_단계_넓은_반경만_제안한다() {
        returned(300);
        when(places.countCandidates(any(), eq(1000.0), any(), any())).thenReturn(1L);
        when(places.countCandidates(any(), eq(2000.0), any(), any())).thenReturn(11L);
        spoken("CURRENT_LOCATION", null, null, null, null, null, "근처");

        LocationSearchResponse response = service.execute(request(HERE, null));

        assertThat(response.status()).isEqualTo(LocationSearchStatus.OK);
        assertThat(response.results()).hasSize(1);
        assertThat(response.results().get(0).distanceMeters()).isEqualTo(300);
        assertThat(response.results().get(0).estimatedWalkMinutes()).isEqualTo(6);
        assertThat(response.candidateCount()).isEqualTo(1);
        assertThat(response.suggestedExpansion()).isEqualTo(new Expansion(2000, 11));
        verify(searchClient, times(1)).search(any(), any(), any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    void 도보_10분은_670m로_거르고_시간을_넘긴_곳_대신_다음_순위를_본다() {
        returned(100, 200, 300, 400, 500);
        when(walkTimes.fetchMinutes(any(), any())).thenReturn(
                OptionalInt.of(5), OptionalInt.of(11), OptionalInt.empty(), OptionalInt.of(10), OptionalInt.of(9));
        when(places.findById(7)).thenReturn(Optional.of(new AnchorPlace(7, "시험궁", "종로", HERE.latitude(), HERE.longitude())));
        spoken("SELECTED_PLACE", null, null, null, 10, "WALK", null);

        LocationSearchResponse response = service.execute(request(null, 7L));

        assertThat(response.appliedLocation().radiusMeters()).isEqualTo(670);
        assertThat(response.results()).extracting(LocationSearchResponse.Item::distanceMeters).containsExactly(100, 400, 500);
        assertThat(response.results()).extracting(LocationSearchResponse.Item::estimatedWalkMinutes).containsExactly(5, 10, 9);
    }

    @Test
    void 길찾기는_다섯_번까지만_부르고_실패하면_추정값을_쓴다() {
        returned(600, 610, 620, 630, 640, 650, 100, 200);
        when(walkTimes.fetchMinutes(any(), any())).thenThrow(new IllegalStateException("길찾기 장애"));
        when(places.findById(7)).thenReturn(Optional.of(new AnchorPlace(7, "시험궁", "종로", HERE.latitude(), HERE.longitude())));
        spoken("SELECTED_PLACE", null, null, null, 10, "WALK", null);

        LocationSearchResponse response = service.execute(request(null, 7L));

        verify(walkTimes, times(5)).fetchMinutes(any(), any());
        assertThat(response.results()).extracting(LocationSearchResponse.Item::distanceMeters).containsExactly(100, 200);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "코앞, 500", "바로 옆, 500", "근처, 1000", "가까운, 1000", "멀지 않은 데, 2000", "-, 1000"
    })
    void 숫자가_없는_표현은_코드가_반경을_정한다(
            String phrase,
            int expectedMeters
    ) {
        spoken("CURRENT_LOCATION", null, null, null, null, null, phrase);

        assertThat(service.execute(request(HERE, null)).appliedLocation().radiusMeters()).isEqualTo(expectedMeters);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"0, -", "20001, -", "-, 0", "-, 299"})
    void 허용_범위를_벗어나면_잘라내지_않고_거절한다(
            Integer meters,
            Integer walkMinutes
    ) {
        spoken("CURRENT_LOCATION", null, null, meters, walkMinutes, null, null);

        assertThat(service.execute(request(HERE, null)).status()).isEqualTo(LocationSearchStatus.INVALID_RANGE);
        verifyNoInteractions(searchClient);
    }

    @Test
    void 허용_범위의_끝값은_받는다() {
        spoken("CURRENT_LOCATION", null, null, 20_000, null, null, null);
        assertThat(service.execute(request(HERE, null)).appliedLocation().radiusMeters()).isEqualTo(20_000);

        spoken("CURRENT_LOCATION", null, null, 1, null, null, null);
        assertThat(service.execute(request(HERE, null)).appliedLocation().radiusMeters()).isEqualTo(1);
    }

    @Test
    void 여기는_고른_장소가_있으면_그곳이고_없으면_현재_위치다() {
        when(places.findById(7)).thenReturn(Optional.of(PALACE));
        spoken("SELECTED_PLACE", null, null, 1000, null, null, null);

        assertThat(service.execute(request(HERE, 7L)).appliedLocation().type()).isEqualTo(LocationType.SELECTED_PLACE);
        assertThat(service.execute(request(HERE, null)).appliedLocation().type()).isEqualTo(LocationType.CURRENT_LOCATION);
    }

    @Test
    void 구_이름은_원을_만들지_않고_구_필터로_거른다() {
        spoken("ADMIN_AREA", null, "종로구", null, null, null, null);

        LocationSearchResponse response = service.execute(request(HERE, null));

        verify(searchClient).search(anyString(), eq(REGION), eq("종로"), any(), eq(3), eq(null), any(), eq(List.of()));
        assertThat(response.appliedLocation().radiusMeters()).isNull();
        assertThat(response.suggestedExpansion()).isNull();
    }

    @Test
    void 형식에_맞지_않으면_한_번만_다시_묻는다() {
        when(llm.chat(any(), any(), any())).thenReturn(
                turn("{}"), turn(json("NONE", null, null, null, null, null, null)));
        assertThat(service.execute(request(null, null)).appliedLocation().type()).isEqualTo(LocationType.NONE);
        verify(llm, times(2)).chat(any(), any(), any());

        answer(json("NAMED_PLACE", null, null, null, null, null, null));
        assertThatThrownBy(() -> service.execute(request(null, null))).isInstanceOf(IllegalStateException.class);
        verify(llm, times(4)).chat(any(), any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void 현재_좌표와_고른_장소_번호는_LLM과_로그용_문자열에_나가지_않는다() {
        spoken("CURRENT_LOCATION", null, null, null, null, null, null);
        LocationSearchRequest request = request(HERE, 987654L);

        service.execute(request);

        ArgumentCaptor<List<LlmMessage>> messages = ArgumentCaptor.forClass(List.class);
        verify(llm).chat(messages.capture(), any(), any());
        assertThat(messages.getValue().toString()).doesNotContain("37.5663", "126.9779", "987654");
        assertThat(request.toString()).doesNotContain("37.5663", "126.9779");
    }

    @Test
    void 장소_DB에_있으면_카카오를_부르지_않는다() {
        when(places.findByName("시험궁")).thenReturn(List.of(PALACE));
        spoken("NAMED_PLACE", "시험궁", null, null, null, null, null);

        assertThat(service.execute(request(null, null)).kakaoAnchor()).isNull();
        verifyNoInteractions(kakao);
    }

    @Test
    void 카카오에서_찾은_곳은_저장할_수_있는_이름과_ID만_응답에_싣는다() {
        when(kakao.find("시험역", null)).thenReturn(new Found(List.of(STATION), true));
        spoken("NAMED_PLACE", "시험역", null, null, null, null, null);

        LocationSearchResponse response = service.execute(request(null, null));

        assertThat(searchedCenter()).isEqualTo(new PlanContext.Coordinate(37.51, 127.01));
        assertThat(response.kakaoAnchor()).isEqualTo(new KakaoAnchor("시험역", null, "11"));
        assertThat(response.appliedLocation().label()).isEqualTo("시험역");
    }

    @Test
    void 카카오_후보가_여럿이거나_이름이_비슷할_뿐이면_고른_ID가_있어야_검색한다() {
        when(kakao.find("시험역", null)).thenReturn(new Found(List.of(STATION), false));
        spoken("NAMED_PLACE", "시험역", null, null, null, null, null);

        LocationSearchResponse ambiguous = service.execute(request(null, null));

        assertThat(ambiguous.status()).isEqualTo(LocationSearchStatus.AMBIGUOUS_PLACE);
        assertThat(ambiguous.kakaoAnchor()).isEqualTo(new KakaoAnchor("시험역", null, null));
        verifyNoInteractions(searchClient);

        assertThat(service.execute(request(null, null).toBuilder().kakaoPlaceId("11").build()).kakaoAnchor().placeId()).isEqualTo("11");
    }

    @Test
    void Kafka_방식은_요청을_저장하므로_카카오_좌표를_쓰지_않는다() {
        spoken("NAMED_PLACE", "시험역", null, null, null, null, null);

        assertThat(service(PlaceSearchTransport.Kind.KAFKA).execute(request(null, null)).status())
                .isEqualTo(LocationSearchStatus.LOCATION_LOOKUP_FAILED);
        verifyNoInteractions(kakao, searchClient);
    }

    @ParameterizedTest
    @CsvSource({"서울, true", "서울에서, true", "서울시, true", "서울특별시, true", "서울 전체에서, true", "서울 도심에서, true", "도심공항터미널, false", "서울역, false", "서울숲, false", "남산, false"})
    void 시도_전체를_말한_것과_역_이름을_가른다(
            String spoken,
            boolean expected
    ) {
        when(legalDistricts.findCodes(any(), any())).thenAnswer(call -> REGION.equals(call.getArgument(0)) ? List.of("11110") : List.of());
        assertThat(service.isWholeRegion(spoken)).isEqualTo(expected);
    }

    @Test
    void Kafka_방식에서는_현재_위치를_보내지_않는다() {
        spoken("CURRENT_LOCATION", null, null, null, null, null, null);

        assertThatThrownBy(() -> service(PlaceSearchTransport.Kind.KAFKA).execute(request(HERE, null)))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(searchClient);
    }

    private LocationSearchService service(PlaceSearchTransport.Kind transport) {
        return new LocationSearchService(
                new LocationQueryParser(llm, mapper, new DefaultResourceLoader(), false),
                List.of(new CurrentLocationResolver(transport), new NamedPlaceResolver(places, kakao, transport), new SelectedPlaceResolver(places),
                        new AdminAreaResolver(), new NoLocationResolver()),
                new LocationRangePolicy(500, 1000, 2000, List.of(500, 1000, 2000, 3000)),
                places,
                legalDistricts,
                searchClient,
                walkTimes
        );
    }

    private static LocationSearchRequest request(
            GeoPoint current,
            Long selectedPlaceId
    ) {
        return new LocationSearchRequest("시험 질문", REGION, current, selectedPlaceId);
    }

    private void spoken(
            String type,
            String name,
            String city,
            Integer meters,
            Integer walkMinutes,
            String travelMode,
            String phrase
    ) {
        answer(json(type, name, city, meters, walkMinutes, travelMode, phrase));
    }

    private void answer(String content) {
        when(llm.chat(any(), any(), any())).thenReturn(turn(content));
    }

    private static LlmTurn turn(String content) {
        return LlmTurn.builder().content(content).build();
    }

    private String json(
            String type,
            String name,
            String city,
            Integer meters,
            Integer walkMinutes,
            String travelMode,
            String phrase
    ) {
        var query = mapper.createObjectNode().put("semantic_query", "걷기 좋은 곳");
        query.putObject("location").put("type", type).put("name", name).put("city", city);
        query.putObject("range").put("distance_meters", meters).put("walk_minutes", walkMinutes)
                .put("travel_mode", travelMode).put("phrase", phrase);
        query.putArray("exclude_place_names");
        return query.toString();
    }

    /** 현재 위치에서 북쪽으로 주어진 거리만큼 떨어진 장소들을 순위대로 돌려준다. */
    private void returned(long... meters) {
        List<PlaceSemanticSearchResult> ranked = LongStream.of(meters)
                .mapToObj(distance -> new PlaceSemanticSearchResult(new PlaceResult(
                        distance, "장소 " + distance, null, REGION, "종로", null, null,
                        HERE.latitude() + distance / METERS_PER_LATITUDE_DEGREE, HERE.longitude(),
                        0.5, null, null, null), 0.5f))
                .toList();
        when(searchClient.search(any(), any(), any(), any(), anyInt(), any(), any(), any())).thenReturn(ranked);
    }

    private PlanContext.Coordinate searchedCenter() {
        ArgumentCaptor<PlanContext.Area> area = ArgumentCaptor.forClass(PlanContext.Area.class);
        verify(searchClient).search(any(), any(), any(), any(), anyInt(), area.capture(), any(), any());
        return area.getValue().center();
    }
}
