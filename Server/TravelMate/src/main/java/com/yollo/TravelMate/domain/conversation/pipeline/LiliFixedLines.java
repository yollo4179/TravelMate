package com.yollo.TravelMate.domain.conversation.pipeline;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.DialogueCut;
import com.yollo.TravelMate.domain.place.location.LocationSearchStatus;
import com.yollo.TravelMate.domain.plan.data.response.PlanningResponse.JobStatus;
import org.springframework.core.io.DefaultResourceLoader;

/**
 * LiLi's lines that need no model call: known job statuses, and the fallback when her own line could not be used.
 * Failures with varying reasons are not here; they go back to LiLi's follow-up.
 */
public final class LiliFixedLines {
    public static final String RESOURCE = "classpath:conversation/persona/lili-fixed-lines-v1.json";

    public enum Line {
        JOB_QUEUED,
        JOB_RUNNING,
        JOB_SUCCEEDED,
        EXPLANATION_UNAVAILABLE,
        // LiLi가 대사에 장소 이야기를 섞었을 때 대신 쓰는 말.
        RECOMMENDATION_READY,
        // 추천한 장소 가운데 조건을 확인하지 못한 곳이 있을 때. 맞는 곳만 골랐다고 말하지 않는다.
        PARTLY_CONFIRMED,
        // 상위 장소가 모두 조건에 맞지 않아 추천할 곳이 없을 때.
        NO_PLACE_MEETS_CONDITIONS,
        REPLY_UNAVAILABLE,
        PLAN_UNAVAILABLE,
        // A template: the server fills in the area the user asked for and what the place data holds.
        OUTSIDE_COVERAGE,
        // Templates for a district the app's selected range leaves out: {city}, {selected}, {pinArea}, {radiusKm}.
        OUTSIDE_SELECTED_REGION,
        OUTSIDE_SELECTED_CITY,
        OUTSIDE_PIN_RANGE,
        // The pin is in or next to that district, but the radius is too small to reach any of its places.
        OUTSIDE_PIN_RANGE_NEARBY,
        // 위치로 찾지 못하고 끝났을 때.
        NEED_LOCATION,
        AMBIGUOUS_PLACE,
        PLACE_NOT_FOUND,
        NO_RESULTS,
        UNSUPPORTED_TRAVEL_MODE,
        INVALID_RANGE,
        // 범위 안의 장소가 부족해 넓힐지 물을 때: {range}, {wider}. 넓히는 것은 사용자가 고른다.
        NO_RESULTS_WIDEN,
        FEW_RESULTS_WIDEN
    }

    private static final Map<JobStatus, Line> STATUS_LINES = Map.of(
            JobStatus.QUEUED, Line.JOB_QUEUED,
            JobStatus.RUNNING, Line.JOB_RUNNING,
            JobStatus.SUCCEEDED, Line.JOB_SUCCEEDED
    );

    private static final Map<LocationSearchStatus, Line> LOCATION_LINES = Map.of(
            LocationSearchStatus.NEED_LOCATION, Line.NEED_LOCATION,
            LocationSearchStatus.AMBIGUOUS_PLACE, Line.AMBIGUOUS_PLACE,
            LocationSearchStatus.PLACE_NOT_FOUND, Line.PLACE_NOT_FOUND,
            LocationSearchStatus.NO_RESULTS, Line.NO_RESULTS,
            LocationSearchStatus.UNSUPPORTED_TRAVEL_MODE, Line.UNSUPPORTED_TRAVEL_MODE,
            LocationSearchStatus.INVALID_RANGE, Line.INVALID_RANGE
    );

    private LiliFixedLines() {}

    public static DialogueCut line(Line line) {
        return Holder.LINES.get(line);
    }

    public static DialogueCut outsideCoverage(
            String requestedRegion,
            String coveredRegions,
            String coveredCategories
    ) {
        var template = line(Line.OUTSIDE_COVERAGE);
        String text = template.text().replace("{requested}", requestedRegion)
                .replace("{regions}", coveredRegions).replace("{categories}", coveredCategories);
        return new DialogueCut(text, template.emotion());
    }

    /** Fills {name} slots; a slot the line does not use is ignored, and a value never contains another slot. */
    public static DialogueCut filled(
            Line line,
            Map<String, String> values
    ) {
        var template = line(line);
        String text = values.entrySet().stream().reduce(template.text(),
                (filledText, slot) -> filledText.replace("{" + slot.getKey() + "}", slot.getValue()), (left, right) -> right);
        return new DialogueCut(text, template.emotion());
    }

    public static DialogueCut line(LocationSearchStatus status) {
        var line = LOCATION_LINES.get(status);
        if (line == null) throw new IllegalArgumentException("No fixed LiLi line for location status " + status);
        return line(line);
    }

    public static DialogueCut line(JobStatus status) {
        var line = STATUS_LINES.get(status);
        if (line == null) throw new IllegalArgumentException("No fixed LiLi line for job status " + status);
        return line(line);
    }

    // Loaded once on first use; a missing line fails before the first lookup reaches a user.
    private static final class Holder {
        private static final Map<Line, DialogueCut> LINES = load();

        private static Map<Line, DialogueCut> load() {
            String json = PromptTemplates.load(new DefaultResourceLoader(), RESOURCE);
            try {
                Map<Line, DialogueCut> lines = new ObjectMapper().readValue(json, new TypeReference<EnumMap<Line, DialogueCut>>() {});
                if (!lines.keySet().containsAll(Arrays.asList(Line.values()))) {
                    throw new IllegalStateException("Every fixed LiLi line needs text and an emotion: " + RESOURCE);
                }
                return Map.copyOf(lines);
            } catch (java.io.IOException exception) {
                throw new IllegalStateException("LiLi fixed lines unavailable: " + RESOURCE, exception);
            }
        }
    }
}
