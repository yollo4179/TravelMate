package com.yollo.TravelMate.domain.conversation.service;

import java.text.DecimalFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Termination;
import com.yollo.TravelMate.domain.conversation.data.LiliBranch;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationRoutingModule;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.data.result.PlaceCoverage;
import com.yollo.TravelMate.domain.place.repository.PlaceScopeRepository;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * A search for a district the app's own range leaves out ends with LiLi asking to change the range, instead of cards
 * from wherever the range happens to be (dev: "종로에서 궁 구경" with the pin left in 송파 returned 송파 parks and
 * spas). LiLi only names the district; whether the range holds it is read from the place data. Plans are not checked
 * here: their area comes from the plan conditions, and an empty area already ends in LiLi's plan-failure reaction.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SearchScopeGate implements LiliDecisionGate {
    private static final DecimalFormat KILOMETERS = new DecimalFormat("0.#");
    private final PlaceCoverageService coverage;
    private final PlaceScopeRepository places;
    private final ConversationAnswerRenderer renderer;
    private final ObjectMapper mapper;

    /** Which of the app's selections leaves the district out, checked in the order the search applies them. */
    public enum Conflict {
        OTHER_REGION_SELECTED(LiliFixedLines.Line.OUTSIDE_SELECTED_REGION),
        OTHER_CITY_SELECTED(LiliFixedLines.Line.OUTSIDE_SELECTED_CITY),
        OUTSIDE_PIN_RANGE(LiliFixedLines.Line.OUTSIDE_PIN_RANGE),
        // The pin's nearest place is in that district itself: "핀이 종로 쪽인데 종로는 범위 밖" would contradict
        // itself, so the line names only the radius.
        RADIUS_TOO_SMALL(LiliFixedLines.Line.OUTSIDE_PIN_RANGE_NEARBY);

        private final LiliFixedLines.Line line;

        Conflict(LiliFixedLines.Line line) {
            this.line = line;
        }
    }

    private record Found(
            Conflict conflict,
            PlaceCoverage.District district,
            String selected,
            String pinArea
    ) {}

    @Override
    public Optional<ConversationResponse> stop(
            ConversationRoutingModule.Turn turn,
            LiliTurns.Decision decision
    ) {
        if (decision.branch() != LiliBranch.SEARCH_PLACES) return Optional.empty();
        var context = turn.request().searchContext();
        if (context == null) return Optional.empty();
        var district = coverage.current().district(decision.requestedRegion(), decision.requestedCity());
        if (district.isEmpty()) return Optional.empty();
        try {
            return find(context, district.get()).map(found -> refuse(decision, context, found));
        } catch (RuntimeException exception) {
            // The check only spares a search that cannot help; when it cannot run, the search runs as before.
            log.warn("search scope unchecked: {}", exception.toString());
            return Optional.empty();
        }
    }

    private Optional<Found> find(
            PlaceSearchContext context,
            PlaceCoverage.District district
    ) {
        String region = district.region().label();
        if (context.region() != null && !context.region().equals(region)) {
            return Optional.of(new Found(Conflict.OTHER_REGION_SELECTED, district, context.region(), null));
        }
        if (context.city() != null && !context.city().equals(district.city())) {
            return Optional.of(new Found(Conflict.OTHER_CITY_SELECTED, district, context.city(), null));
        }
        if (context.area() == null || places.countInside(region, district.city(), context.area()) > 0) return Optional.empty();
        var pinArea = places.nearestCity(context.area()).filter(city -> !city.equals(district.city()));
        return Optional.of(new Found(pinArea.isPresent() ? Conflict.OUTSIDE_PIN_RANGE : Conflict.RADIUS_TOO_SMALL,
                district, null, pinArea.orElse(null)));
    }

    private ConversationResponse refuse(
            LiliTurns.Decision decision,
            PlaceSearchContext context,
            Found found
    ) {
        String radius = context.area() == null ? "" : KILOMETERS.format(context.area().radiusMeters() / 1000.0);
        var event = mapper.createObjectNode().put("conflict", found.conflict().name()).put("branch", decision.branch().name())
                .put("requestedCity", decision.requestedCity()).put("region", found.district().region().label())
                .put("city", found.district().city()).put("selected", found.selected()).put("pinArea", found.pinArea());
        if (context.area() != null) event.put("radiusMeters", context.area().radiusMeters());
        ObservationContext.record(ObservationContext.Event.SEARCH_SCOPE, event);
        var cut = LiliFixedLines.filled(found.conflict().line, Map.of(
                "city", PlaceCoverage.District.spoken(found.district().city()),
                "selected", found.selected() == null ? "" : PlaceCoverage.District.spoken(found.selected()),
                "pinArea", found.pinArea() == null ? "" : PlaceCoverage.District.spoken(found.pinArea()),
                "radiusKm", radius));
        return renderer.dialogue(null, decision.intent(), List.of(), List.of(cut), List.of(), Termination.COMPLETED, 1, List.of());
    }
}
