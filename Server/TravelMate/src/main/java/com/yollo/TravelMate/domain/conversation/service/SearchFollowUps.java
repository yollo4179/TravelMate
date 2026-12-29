package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.data.ConversationIntent;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.LiliBranch;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousSearch;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousUse;
import com.yollo.TravelMate.domain.conversation.data.SearchMemory;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationRoutingModule;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.repository.RecommendationJobRepository;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.location.LocationSearchService;

import lombok.RequiredArgsConstructor;

/**
 * 앞 추천을 다시 찾는 말("여기는 빼고 다른 데", "더 넓게 찾아줘")은 앞에서 말한 조건과 범위를 그대로 쓰고 바뀐 것만 고친다.
 * 할 일이 정해져 있어 LLM에 묻지 않는다.
 */
@Component
@RequiredArgsConstructor
public class SearchFollowUps {

    private final RecommendationJobRepository jobs;
    private final LocationSearchService locations;

    /** @param decision 다시 찾기로 정했으면 그 결정. LLM이 읽어야 하는 말이면 null */
    public record FollowUp(
            ConversationRoutingModule.Turn turn,
            LiliTurns.Decision decision
    ) {}

    public FollowUp execute(ConversationRoutingModule.Turn turn) {
        ConversationRequest request = turn.request();
        if (!List.of(ConversationIntent.AUTO, ConversationIntent.RECOMMENDATION).contains(request.intentHint())) return new FollowUp(turn, null);
        return memory(turn)
                .map(memory -> request.location().previous().use().saysNothingNew()
                        ? repeated(turn, memory, request.location(), List.of())
                        : continued(turn, memory))
                .orElseGet(() -> new FollowUp(turn, null));
    }

    /** LLM이 뺄 순번을 읽었을 때. 순번만 말했으면 앞 검색을 그대로 되풀이한다. */
    public FollowUp excluding(
            ConversationRoutingModule.Turn turn,
            LiliTurns.Decision decision
    ) {
        var memory = decision.excludePositions().isEmpty() ? Optional.<SearchMemory>empty() : memory(turn);
        if (memory.isEmpty()) return new FollowUp(turn, decision);
        ConversationRequest request = turn.request();
        if (!FollowUpWords.onlyDropsPositions(request.message())) return new FollowUp(with(turn, keepingLocation(request, request.location())), decision);
        return repeated(turn, memory.get(), anchorOf(memory.get(), request.location(), null), decision.excludePositions());
    }

    private Optional<SearchMemory> memory(ConversationRoutingModule.Turn turn) {
        SearchLocation location = turn.request().location();
        if (location == null || location.previous() == null) return Optional.empty();
        return jobs.findMemory(location.previous().jobId(), turn.userUid())
                .map(memory -> memory.withoutBodyCondition(location.previous().use() == PreviousUse.WITHOUT_BODY_CONDITION));
    }

    private FollowUp continued(
            ConversationRoutingModule.Turn turn,
            SearchMemory memory
    ) {
        ConversationRequest request = turn.request();
        String rest = FollowUpWords.rest(request.message());
        boolean nothingElse = FollowUpWords.saysNoCondition(rest);
        boolean asksToDrop = FollowUpWords.dropsShown(request.message()) || nothingElse && FollowUpWords.asksElsewhere(request.message());
        boolean drops = asksToDrop && request.displayedResult() != null;
        OptionalInt wider = FollowUpWords.asksWider(request.message()) && memory.wanted() != null
                ? locations.widerRadius(memory.wanted())
                : OptionalInt.empty();
        // 확인된 곳이 없어 보인 카드가 없으면 뺄 것도 없다. 같은 조건으로 다시 찾아 결과와 고를 것을 그대로 알린다.
        if (asksToDrop && !drops && nothingElse && wider.isEmpty()) return repeated(turn, memory, anchorOf(memory, request.location(), null), List.of());
        if (!drops && wider.isEmpty()) return new FollowUp(turn, null);
        ConversationRequest changed = drops ? request.withExcludedPlaces(dropped(request)) : request;
        SearchLocation location = anchorOf(memory, request.location(), wider.isPresent() ? wider.getAsInt() : null);
        if (nothingElse) return repeated(with(turn, changed), memory, location, List.of());
        return new FollowUp(with(turn, keepingLocation(changed.withMessage(rest).withExcludedPlaces(memory.excludedPlaceIds()), location)), null);
    }

    /** 카드에서 고른 장소는 빼 달라는 곳이지 찾는 기준이 아니므로, 기준은 앞 추천의 것을 쓴다. */
    private static SearchLocation anchorOf(
            SearchMemory memory,
            SearchLocation sent,
            Integer radiusMeters
    ) {
        return new SearchLocation(sent.current(), memory.selectedPlaceId(), memory.kakaoPlaceId(), radiusMeters, sent.previous());
    }

    private static ConversationRequest keepingLocation(
            ConversationRequest request,
            SearchLocation location
    ) {
        return request.withLocation(new SearchLocation(
                location.current(),
                location.selectedPlaceId(),
                location.kakaoPlaceId(),
                location.radiusMeters(),
                new PreviousSearch(location.previous().jobId(), PreviousUse.KEEP_LOCATION)
        ));
    }

    /** 카드에서 고른 장소가 있으면 그곳만, 없으면 지금 보이는 곳을 모두 뺀다. */
    private static List<Long> dropped(ConversationRequest request) {
        List<Long> shown = request.displayedResult().placeIds();
        Long selected = request.location().selectedPlaceId();
        return selected != null && shown.contains(selected) ? List.of(selected) : shown;
    }

    private static FollowUp repeated(
            ConversationRoutingModule.Turn turn,
            SearchMemory memory,
            SearchLocation location,
            List<Integer> excludePositions
    ) {
        var again = new SearchLocation(
                location.current(),
                Optional.ofNullable(location.selectedPlaceId()).orElse(memory.selectedPlaceId()),
                Optional.ofNullable(location.kakaoPlaceId()).orElse(memory.kakaoPlaceId()),
                location.radiusMeters(),
                new PreviousSearch(location.previous().jobId(), location.previous().use().saysNothingNew() ? location.previous().use() : PreviousUse.REPEAT)
        );
        var use = location.previous().use();
        var asked = use.isSearchOption() ? turn.request().withSearchContext(filters(memory, use)) : turn.request();
        var line = LiliFixedLines.line(LiliFixedLines.Line.SEARCH_STARTED);
        return new FollowUp(
                with(turn, asked.withMessage(memory.message()).withExcludedPlaces(memory.excludedPlaceIds()).withLocation(again)),
                new LiliTurns.Decision(
                        LiliBranch.SEARCH_PLACES,
                        ConversationIntent.RECOMMENDATION,
                        use == PreviousUse.WHOLE_REGION && memory.wanted() != null
                                ? RecommendationSearch.wantedPlace(memory.wanted(), memory.query()) : memory.query(),
                        null,
                        null,
                        excludePositions,
                        line.emotion(),
                        line.text(),
                        List.of()
                )
        );
    }

    /** 고른 것은 앞 검색을 이어 가는 것이므로, 그새 바뀌었을 수 있는 화면의 필터 대신 그때 쓴 것을 쓴다. */
    private static PlaceSearchContext filters(
            SearchMemory memory,
            PreviousUse use
    ) {
        return memory.searchContext() == null || use != PreviousUse.WHOLE_REGION ? memory.searchContext() : memory.searchContext().inWholeRegion();
    }

    private static ConversationRoutingModule.Turn with(
            ConversationRoutingModule.Turn turn,
            ConversationRequest request
    ) {
        return new ConversationRoutingModule.Turn(turn.userUid(), turn.turnKey(), request, turn.progress());
    }
}
