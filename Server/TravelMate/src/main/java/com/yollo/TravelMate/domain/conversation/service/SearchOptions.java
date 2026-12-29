package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Termination;
import com.yollo.TravelMate.domain.conversation.data.DialogueCut;
import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousUse;
import com.yollo.TravelMate.domain.conversation.data.SearchOption;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines.Line;
import com.yollo.TravelMate.domain.conversation.repository.RecommendationJobRepository;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationSearchStatus;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository.CatalogPlace;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;

import lombok.RequiredArgsConstructor;

/** 추천할 곳이 없을 때 고를 수 있는 다음 검색을 정하고, 고른 것을 다음 검색에 적용한다. 쓸 수 있는 것만 보이고 한 번 고른 것은 다시 보이지 않는다. */
@Component
@RequiredArgsConstructor
public class SearchOptions {
    private static final String WHOLE_REGION_LABEL = "%s 전체로 넓혀서 찾기";
    private static final String NEXT_CANDIDATES_LABEL = "다음 후보 더 찾기";
    private static final String SIMILAR_TYPES_LABEL = "비슷한 곳 보기";
    private final RecommendationJobRepository jobs;
    private final RecommendationSearch searches;
    private final PlaceTypes types;
    private final PlaceCardRepository cards;
    private final PlaceCoverageService coverage;
    private final ObjectMapper mapper;

    /**
     * @param option 사용자가 고른 것
     * @param others 같은 결과에서 고르지 않은 것
     * @param widerRadiusMeters 같은 결과에서 제안한 반경, 없으면 null
     */
    record Pressed(
            SearchOption option,
            List<SearchOption> others,
            Integer widerRadiusMeters
    ) {
        /** 구에서 전체로 넓히면 찾는 범위가 달라지므로 고를 것을 새로 정한다. */
        private boolean keepsRange() {
            return option.use() != PreviousUse.WHOLE_REGION;
        }
    }

    /** 앱은 무엇을 골랐는지만 보내므로 나머지는 저장해 둔 앞 결과에서 읽는다. */
    Optional<Pressed> pressed(
            String userUid,
            ConversationRequest request
    ) {
        if (request.location() == null || request.location().previous() == null || !request.location().previous().use().isSearchOption()) return Optional.empty();
        var previous = request.location().previous();
        return jobs.get(previous.jobId(), userUid).map(job -> job.result()).flatMap(result -> {
            List<SearchOption> offered = StreamSupport.stream(result.path("nextSearches").spliterator(), false)
                    .map(option -> mapper.convertValue(option, SearchOption.class)).toList();
            JsonNode wider = result.path("location").path("widerRadiusMeters");
            return offered.stream().filter(option -> option.use() == previous.use()).findFirst().map(option -> new Pressed(
                    option,
                    offered.stream().filter(other -> other.use() != option.use()).toList(),
                    wider.isInt() ? wider.asInt() : null
            ));
        });
    }

    /** 이번 검색에서만 뺄 장소. 사용자가 빼 달라고 한 것이 아니므로 저장하지 않는다. */
    List<Long> skipped(SearchOption pressed) {
        return pressed.placeTypes().isEmpty() ? pressed.seenPlaceIds() : withoutTypes(isOneOf(pressed.placeTypes()));
    }

    /** 비슷한 곳을 찾을 때 넓힐 반경은 비슷한 곳만 센 것이라 쓰지 않는다. */
    static RecommendationSearch.Found applied(
            RecommendationSearch.Found found,
            SearchOption pressed
    ) {
        if (pressed.placeTypes().isEmpty()) return found;
        return new RecommendationSearch.Found(
                found.prepared(),
                found.location() == null ? null : found.location().withoutWider(),
                found.walkableOnly(),
                found.unusableSentences(),
                pressed.placeTypes()
        );
    }

    /**
     * @param answered 추천할 곳이 없으면 비슷한 곳을 찾을 종류가 들어 있을 수 있다
     * @param pressed 이번 검색이 앞 결과에서 고른 것이면 그것, 아니면 null
     */
    ConversationResponse execute(
            ConversationRequest request,
            LocationQuery wanted,
            RecommendationSearch.Found found,
            ConversationResponse answered,
            Pressed pressed
    ) {
        boolean searched = found.location() == null || List.of(LocationSearchStatus.OK, LocationSearchStatus.NO_RESULTS).contains(found.location().status());
        if (!answered.items().isEmpty() || answered.termination() != Termination.COMPLETED || found.walkableOnly() || !searched) {
            return answered.toBuilder().nextSearches(List.of()).build();
        }
        boolean keepsRange = pressed != null && pressed.keepsRange();
        List<SearchOption> options = keepsRange ? pressed.others() : Stream.concat(
                wider(request, wanted, found).stream(),
                answered.nextSearches().stream().filter(option -> hasPlaces(request, wanted, option))
        ).toList();
        LocationGuide guide = keepsRange && answered.location() != null ? answered.location().withWider(pressed.widerRadiusMeters()) : answered.location();
        boolean canChoose = !options.isEmpty() || guide != null && guide.widerRadiusMeters() != null;
        var line = LiliFixedLines.line(canChoose ? Line.NOTHING_FITS : Line.NO_PLACE_MEETS_CONDITIONS);
        // 몸 상태를 뺐다는 말처럼 앞에 붙은 말은 남기고 결과를 말한 마지막 대사만 바꾼다.
        List<DialogueCut> dialogue = Stream.concat(answered.dialogue().stream().limit(Math.max(0, answered.dialogue().size() - 1)), Stream.of(line)).toList();
        return answered.toBuilder().nextSearches(options).location(guide)
                .message(dialogue.get(0).text()).emotion(dialogue.get(0).emotion()).dialogue(dialogue).build();
    }

    /** 표에 이어 둔 종류. 말한 종류가 없거나 표에 없으면 비어 있다. */
    static List<SearchOption> similar(List<String> similarTypes) {
        return similarTypes.isEmpty() ? List.of() : List.of(new SearchOption(PreviousUse.SIMILAR_TYPES, SIMILAR_TYPES_LABEL, similarTypes, List.of()));
    }

    /** 반경, 구에서 전체로, 다음 후보 차례로 쓸 수 있는 첫 번째. 반경은 위치 안내에 이미 들어 있어 여기서는 만들지 않는다. */
    private Optional<SearchOption> wider(
            ConversationRequest request,
            LocationQuery wanted,
            RecommendationSearch.Found found
    ) {
        LocationType type = wanted.location().type();
        if (type.hasRadius()) return Optional.empty();
        var filters = request.searchContext();
        if (type == LocationType.ADMIN_AREA || filters != null && (filters.city() != null || filters.area() != null)) {
            return Optional.of(new SearchOption(PreviousUse.WHOLE_REGION, WHOLE_REGION_LABEL.formatted(region(filters)), List.of(), List.of()));
        }
        var result = found.prepared().result();
        if (result == null || result.publicData().size() < DecisionMethod.SINGLE_CALL.candidates()) return Optional.empty();
        List<Long> seen = StreamSupport.stream(result.publicData().spliterator(), false).map(card -> card.path("placeId").asLong()).toList();
        return Optional.of(new SearchOption(PreviousUse.NEXT_CANDIDATES, NEXT_CANDIDATES_LABEL, List.of(), seen));
    }

    private String region(PlaceSearchContext filters) {
        if (filters != null && filters.region() != null) return filters.region();
        List<String> regions = coverage.current().regionLabels();
        return regions.size() == 1 ? regions.get(0) : "지역";
    }

    private boolean hasPlaces(
            ConversationRequest request,
            LocationQuery wanted,
            SearchOption option
    ) {
        return searches.count(request.withExcludedPlaces(skipped(option)), wanted) > 0;
    }

    private Predicate<CatalogPlace> isOneOf(List<String> placeTypes) {
        return place -> types.confirmed(placeTypes, place.name(), place.sourceCategory()).isPresent();
    }

    private List<Long> withoutTypes(Predicate<CatalogPlace> wantedType) {
        return cards.findActive().stream().filter(wantedType.negate()).map(CatalogPlace::placeId).toList();
    }
}
