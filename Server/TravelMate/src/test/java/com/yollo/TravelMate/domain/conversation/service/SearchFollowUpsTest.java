package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.yollo.TravelMate.domain.conversation.data.CharacterEmotion;
import com.yollo.TravelMate.domain.conversation.data.ConversationIntent;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.DisplayedResult;
import com.yollo.TravelMate.domain.conversation.data.LiliBranch;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousSearch;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousUse;
import com.yollo.TravelMate.domain.conversation.data.BodyHandling;
import com.yollo.TravelMate.domain.conversation.data.RemainingWish;
import com.yollo.TravelMate.domain.conversation.data.SearchMemory;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationRoutingModule.Turn;
import com.yollo.TravelMate.domain.conversation.repository.RecommendationJobRepository;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationSearchService;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

class SearchFollowUpsTest {

    private static final String OWNER = "owner";
    private static final String ASKED = "홍대입구역 근처에서 조용한 곳";
    private final UUID jobId = UUID.randomUUID();
    private final RecommendationJobRepository jobs = mock(RecommendationJobRepository.class);
    private final LocationSearchService locations = mock(LocationSearchService.class);
    private final SearchFollowUps followUps = new SearchFollowUps(jobs, locations);

    @BeforeEach
    void aSearchCameBefore() {
        var wanted = new LocationQuery("조용한 곳", new LocationQuery.Location(LocationType.NAMED_PLACE, "홍대입구역", null),
                new LocationQuery.Range(null, null, null, "근처"), List.of());
        when(jobs.findMemory(jobId, OWNER)).thenReturn(Optional.of(new SearchMemory(ASKED, "홍대입구역 조용한 곳",
                new PlaceSearchContext(null, null, null, List.of(9L), null), null, "21160803", wanted, null)));
        when(locations.widerRadius(any())).thenReturn(OptionalInt.of(2000));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", delimiter = '|', textBlock = """
            여기는 빼고 다른 데             | 1 2 3 9 | -
            거기 말고 다른 곳 추천해 줘     | 1 2 3 9 | -
            다른 데는 없어?                 | 1 2 3 9 | -
            더 넓게 찾아줘                  | 9       | 2000
            범위 좀 넓혀 줘                 | 9       | 2000
            여기는 빼고 더 넓게 찾아줘      | 1 2 3 9 | 2000
            """)
    void theEarlierQuestionIsSearchedAgainWithoutAskingTheModel(
            String message,
            String excluded,
            Integer radius
    ) {
        var followUp = followUps.execute(turn(message, PreviousUse.CONTEXT, null));

        assertThat(followUp.decision().branch()).isEqualTo(LiliBranch.SEARCH_PLACES);
        assertThat(followUp.decision().searchQuery()).isEqualTo("홍대입구역 조용한 곳");
        var request = followUp.turn().request();
        assertThat(request.message()).isEqualTo(ASKED);
        assertThat(request.searchContext().excludePlaceIds())
                .containsExactlyInAnyOrderElementsOf(Arrays.stream(excluded.split(" ")).map(Long::valueOf).toList());
        assertThat(request.location()).isEqualTo(new SearchLocation(null, null, "21160803", radius, new PreviousSearch(jobId, PreviousUse.REPEAT)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"강남역 쪽은?", "더 넓은 곳 찾아줘", "첫 번째는 빼고 다시 찾아줘", "고마워", "다시 찾아줘", "홍대 말고 강남에서 찾아줘"})
    void everythingElseIsLeftToTheModel(String message) {
        var given = turn(message, PreviousUse.CONTEXT, null);

        assertThat(followUps.execute(given)).isEqualTo(new SearchFollowUps.FollowUp(given, null));
    }

    @Test
    void aNewConditionIsReadByTheModelButTheShownPlacesAreAlreadyDropped() {
        var followUp = followUps.execute(turn("여기 말고 더 조용한 데", PreviousUse.CONTEXT, null));

        assertThat(followUp.decision()).isNull();
        assertThat(followUp.turn().request().message()).isEqualTo("더 조용한 데");
        assertThat(followUp.turn().request().searchContext().excludePlaceIds()).containsExactlyInAnyOrder(1L, 2L, 3L, 9L);
        assertThat(followUp.turn().request().location().previous().use()).isEqualTo(PreviousUse.KEEP_LOCATION);
    }

    @Test
    void theBodyConditionIsNotRepeated() {
        var before = jobs.findMemory(jobId, OWNER).orElseThrow();
        when(jobs.findMemory(jobId, OWNER)).thenReturn(Optional.of(new SearchMemory("임신한 아내랑 갈 조용한 곳", "임신부 조용한 곳",
                before.searchContext(), null, "21160803", before.wanted(), null, new RemainingWish("조용한 곳 알려줘", "조용한 곳"), BodyHandling.NARROWED)));

        var followUp = followUps.execute(turn("다른 데는 없어?", PreviousUse.CONTEXT, null));

        assertThat(followUp.decision().searchQuery()).isEqualTo("조용한 곳");
        assertThat(followUp.turn().request().message()).isEqualTo("조용한 곳 알려줘");
    }

    /** 안내한 뒤 단추를 눌렀을 때만 나머지 바람으로 찾는다. 그냥 다시 물으면 처음 말 그대로다. */
    @Test
    void droppingTheBodyConditionSearchesOnlyWhatIsLeft() {
        var before = jobs.findMemory(jobId, OWNER).orElseThrow();
        when(jobs.findMemory(jobId, OWNER)).thenReturn(Optional.of(new SearchMemory("임신한 아내랑 갈 조용한 곳", "임신부 조용한 곳",
                before.searchContext(), null, "21160803", before.wanted(), null, new RemainingWish("조용한 곳 알려줘", "조용한 곳"), BodyHandling.GUIDED)));

        var pressed = followUps.execute(turn("몸 상태는 빼고 찾아보기", PreviousUse.WITHOUT_BODY_CONDITION, null)).turn().request();
        var again = followUps.execute(turn("다른 데는 없어?", PreviousUse.CONTEXT, null)).turn().request();

        assertThat(pressed.message()).isEqualTo("조용한 곳 알려줘");
        assertThat(pressed.location().previous().use()).isEqualTo(PreviousUse.WITHOUT_BODY_CONDITION);
        assertThat(again.message()).isEqualTo("임신한 아내랑 갈 조용한 곳");
        assertThat(again.location().previous().use()).isEqualTo(PreviousUse.REPEAT);
    }

    /** 고른 뒤에 화면의 필터가 바뀌었어도 앞 검색의 것을 쓰고, 전체로 넓힐 때만 구와 지도 핀을 푼다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", textBlock = """
            WHOLE_REGION,    -,    조용한 곳
            NEXT_CANDIDATES, 마포, 홍대입구역 조용한 곳
            SIMILAR_TYPES,   마포, 홍대입구역 조용한 곳
            """)
    void aChosenSearchRepeatsTheEarlierOne(
            PreviousUse use,
            String city,
            String query
    ) {
        var before = jobs.findMemory(jobId, OWNER).orElseThrow();
        when(jobs.findMemory(jobId, OWNER)).thenReturn(Optional.of(new SearchMemory(ASKED, before.query(),
                new PlaceSearchContext("서울", "마포", null, List.of(9L), null), null, null, before.wanted(), null)));

        var followUp = followUps.execute(turn("아래에서 고름", use, null));

        assertThat(followUp.decision().searchQuery()).isEqualTo(query);
        assertThat(followUp.turn().request().message()).isEqualTo(ASKED);
        assertThat(followUp.turn().request().searchContext()).isEqualTo(new PlaceSearchContext("서울", city, null, List.of(9L), null));
        assertThat(followUp.turn().request().location().previous().use()).isEqualTo(use);
    }

    @Test
    void whenNoCardWasShownThereIsNothingToDropAndTheSameSearchAnswersAgain() {
        var asked = turn("여기는 빼고 다른 데", PreviousUse.CONTEXT, null).request();
        var request = new ConversationRequest(asked.message(), null, List.of()).withLocation(asked.location());

        var followUp = followUps.execute(new Turn(OWNER, UUID.randomUUID(), request));

        assertThat(followUp.decision().searchQuery()).isEqualTo("홍대입구역 조용한 곳");
        assertThat(followUp.turn().request().message()).isEqualTo(ASKED);
        assertThat(followUp.turn().request().searchContext().excludePlaceIds()).containsExactly(9L);
    }

    @Test
    void theCardTheUserPickedIsTheOneToDrop() {
        var request = followUps.execute(turn("여기는 빼고 다른 데", PreviousUse.CONTEXT, 2L)).turn().request();

        assertThat(request.searchContext().excludePlaceIds()).containsExactlyInAnyOrder(2L, 9L);
        assertThat(request.location().selectedPlaceId()).isNull();
    }

    @Test
    void positionsReadByTheModelKeepTheEarlierSearch() {
        var decision = new LiliTurns.Decision(LiliBranch.SEARCH_PLACES, ConversationIntent.RECOMMENDATION, "다른 곳", null, null,
                List.of(1), CharacterEmotion.GUIDING, "찾아볼게!", List.of());

        var followUp = followUps.excluding(turn("첫 번째는 빼고 다시 찾아줘", PreviousUse.CONTEXT, null), decision);

        assertThat(followUp.decision().searchQuery()).isEqualTo("홍대입구역 조용한 곳");
        assertThat(followUp.decision().excludePositions()).containsExactly(1);
        assertThat(followUp.turn().request().message()).isEqualTo(ASKED);
    }

    @Test
    void afterThePositionArrivesTheSameQuestionGoesOnWithIt() {
        var here = new SearchLocation.Position(37.5, 127.0);
        var request = new ConversationRequest("내 근처 조용한 곳", null, List.of())
                .withLocation(new SearchLocation(here, null, null, null, new PreviousSearch(jobId, PreviousUse.REPEAT)));

        var followUp = followUps.execute(new Turn(OWNER, UUID.randomUUID(), request));

        assertThat(followUp.decision()).isNotNull();
        assertThat(followUp.turn().request().location().currentPoint()).isEqualTo(GeoPoint.of(37.5, 127.0));
    }

    @Test
    void anotherUsersJobIsNotUsed() {
        var given = new Turn("stranger", UUID.randomUUID(), turn("더 넓게 찾아줘", PreviousUse.CONTEXT, null).request());
        when(jobs.findMemory(jobId, "stranger")).thenReturn(Optional.empty());

        assertThat(followUps.execute(given).decision()).isNull();
    }

    private Turn turn(
            String message,
            PreviousUse use,
            Long selectedPlaceId
    ) {
        var request = new ConversationRequest(message, null, List.of(), null, ConversationIntent.AUTO, new DisplayedResult(jobId, List.of(1L, 2L, 3L)))
                .withLocation(new SearchLocation(null, selectedPlaceId, null, null, new PreviousSearch(jobId, use)));
        return new Turn(OWNER, UUID.randomUUID(), request);
    }
}
