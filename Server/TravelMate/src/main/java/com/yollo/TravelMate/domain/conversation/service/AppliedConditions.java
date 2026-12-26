package com.yollo.TravelMate.domain.conversation.service;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.location.LocationType;

/**
 * 코드가 검색하면서 이미 확인한 거리와 지역. 판정 입력에 표시하고, LLM이 그래도 조건으로 적으면 뺀다.
 *
 * @param labels 확인한 내용(예: "창경궁에서 1km 안"). 좌표는 넣지 않는다
 * @param anchors 조건에서 뺄 기준 장소와 지역 이름
 */
record AppliedConditions(
        List<String> labels,
        List<String> anchors
) {

    static final AppliedConditions NONE = new AppliedConditions(List.of(), List.of());

    // 현재 위치나 고른 장소를 기준으로 찾을 때 사용자가 이름 대신 쓰는 말.
    private static final List<String> SPOKEN_ANCHORS = List.of("현재 위치", "내 위치", "내 근처", "내 주변", "지금 있는 곳", "여기");
    // "미타사(성동)"를 조건에는 "미타사"로 적을 수 있다.
    private static final Pattern NAME_QUALIFIER = Pattern.compile("\\([^)]*\\)|\\[[^\\]]*\\]");
    // "높이 100m 산"처럼 거리가 아닌 숫자는 남기려고 범위를 뜻하는 말이 붙은 숫자만 찾는다.
    private static final Pattern RANGE = Pattern.compile(
            "(?:반경\\s*)?\\d+(?:\\.\\d+)?\\s*(?:km|킬로미터|킬로|m|미터)\\s*(?:이내|안|내|거리)"
                    + "|(?:도보|걸어서)\\s*(?:로\\s*)?(?:약\\s*)?\\d+\\s*분(?:\\s*(?:이내|안|내|거리))?");
    // "창경궁처럼 한적함"은 창경궁과 견준 조건이라 남기고, 위치를 뜻하는 말이 붙거나 이름만 있을 때만 뺀다.
    private static final String AFTER_ANCHOR = "구?(?:\\s*(?:에서|서|근처|주변|인근|부근|안|내|의|에|와|과))*(?=\\s|$)";
    private static final Pattern LOCATION_WORD = Pattern.compile(
            "(?:에서|에|의|과|와|로|부터|까지|구|안|내|이내|근처|주변|인근|부근|거리|범위|반경|지역|위치|현재|지금|여기|가까운|가까움|가까이|있음|있는|위치함|곳|장소"
                    + "|\\d+(?:\\.\\d+)?(?:km|m|분))(?:에서|에|의|인|로)?");

    /** @param guide 위치로 찾지 않았으면 null */
    static AppliedConditions of(
            PlaceSearchContext filters,
            LocationGuide guide
    ) {
        List<String> areas = filters == null ? List.of()
                : Stream.of(filters.region(), filters.city()).filter(Objects::nonNull).toList();
        var applied = guide == null ? null : guide.applied();
        return new AppliedConditions(
                Stream.concat(
                        areas.isEmpty() ? Stream.empty() : Stream.of(String.join(" ", areas) + " 안"),
                        applied == null ? Stream.empty() : Stream.of(label(guide))
                ).toList(),
                Stream.concat(
                        areas.stream(),
                        applied == null ? Stream.empty()
                                : Stream.concat(
                                        Stream.of(applied.label(), NAME_QUALIFIER.matcher(applied.label()).replaceAll("").strip()),
                                        SPOKEN_ANCHORS.stream()
                                ).distinct()
                ).toList()
        );
    }

    private static String label(LocationGuide guide) {
        var applied = guide.applied();
        return applied.type() == LocationType.ADMIN_AREA ? applied.label() + " 안" : "%s에서 %s 안".formatted(applied.label(), guide.range());
    }

    /** 거리와 지역을 뺀 조건. 그 말뿐인 조건이면 비어 있다. */
    Optional<String> withoutApplied(String condition) {
        if (labels.isEmpty()) return Optional.of(condition);
        String rest = RANGE.matcher(anchors.stream()
                .reduce(condition, (text, anchor) -> text.replaceAll("(?<![가-힣])" + Pattern.quote(anchor) + AFTER_ANCHOR, " "))).replaceAll(" ");
        List<String> words = Arrays.stream(rest.strip().split("\\s+")).toList();
        if (words.stream().allMatch(word -> word.isEmpty() || LOCATION_WORD.matcher(word).matches())) return Optional.empty();
        if (rest.equals(condition)) return Optional.of(condition);
        // 이름과 숫자를 뺀 자리에 남은 "에서", "에"만 앞에서 걷어 낸다.
        return Optional.of(words.stream().dropWhile(word -> LOCATION_WORD.matcher(word).matches()).collect(Collectors.joining(" ")));
    }
}
