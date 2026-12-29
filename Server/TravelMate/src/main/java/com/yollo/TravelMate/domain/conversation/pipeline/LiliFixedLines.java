package com.yollo.TravelMate.domain.conversation.pipeline;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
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
        // 장소를 찾기 시작할 때. 위치를 아직 적용하지 않아 어디를 찾는지는 말하지 않는다.
        SEARCH_STARTED,
        JOB_QUEUED,
        JOB_RUNNING,
        JOB_SUCCEEDED,
        // 위치만 말해서 확인할 조건이 없을 때.
        RECOMMENDATION_READY,
        // 말한 조건이 모두 확인된 곳이 3곳일 때, 1~2곳일 때, 없을 때: {said}, {count}, {within}, {wider}.
        CONFIRMED,
        FEW_CONFIRMED,
        FEW_CONFIRMED_WIDEN,
        NONE_CONFIRMED,
        // 수식어를 확인하지 못한 곳을 함께 추천할 때: {count}.
        SOME_UNCHECKED,
        // "다른 후보 더 보기"를 골랐을 때.
        UNCONFIRMED_SHOWN,
        // "조건이 딱 확인되지는 않은 곳"을 보일 때.
        PARTLY_CONFIRMED,
        // 몸 상태를 말한 질문: 다닐 수 있다고 적힌 곳만 찾은 결과에 붙이는 말, 그런 곳이 없을 때.
        WALKABLE_CHECK_AGAIN,
        NO_WALKABLE_PLACE,
        // 몸 상태를 말한 질문에 추천 대신 하는 말, 사용자가 몸 상태를 빼고 찾기로 한 결과에 붙이는 말.
        BODY_GUIDE,
        BODY_CONDITION_IGNORED,
        JUDGMENT_UNAVAILABLE,
        SEARCH_FAILED,
        // 찾은 장소가 모두 조건에 맞지 않고 더 넓힐 수도 없을 때.
        NO_PLACE_MEETS_CONDITIONS,
        // 추천할 곳이 없고 고를 수 있는 다음 검색이 있을 때, 비슷한 종류로 찾은 곳을 보일 때.
        NOTHING_FITS,
        SIMILAR_FOUND,
        REPLY_UNAVAILABLE,
        // 하루 LLM 비용 상한에 닿았을 때.
        DAILY_LIMIT,
        // LLM 공급자 계정의 크레딧이 없을 때.
        CREDIT_EXHAUSTED,
        PLAN_UNAVAILABLE,
        // A template: the server fills in the regions the place data holds.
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
        LOCATION_LOOKUP_FAILED,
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
            LocationSearchStatus.LOCATION_LOOKUP_FAILED, Line.LOCATION_LOOKUP_FAILED,
            LocationSearchStatus.NO_RESULTS, Line.NO_RESULTS,
            LocationSearchStatus.UNSUPPORTED_TRAVEL_MODE, Line.UNSUPPORTED_TRAVEL_MODE,
            LocationSearchStatus.INVALID_RANGE, Line.INVALID_RANGE
    );

    private LiliFixedLines() {}

    public static DialogueCut line(Line line) {
        return Holder.LINES.get(line);
    }

    public static DialogueCut outsideCoverage(List<String> coveredRegions) {
        return filled(Line.OUTSIDE_COVERAGE, Map.of("regions", String.join("·", coveredRegions)));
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
