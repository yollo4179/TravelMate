package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.yollo.TravelMate.domain.conversation.data.DialogueCut;
import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines.Line;

/** 추천 결과에 맞는 정해진 대사를 고른다. 몇 곳이 확인됐는지는 서버가 알고 있어 LLM에 묻지 않는다. */
final class RecommendationLines {

    // "조용한 곳", "조용함" → "조용하다고", "사람이 적은 곳" → "사람이 적다고". 모르는 말은 바꾸지 않는다.
    private static final Pattern HADA = Pattern.compile("(.*[가-힣])(?:한 (?:곳|데|장소)|(?<!포)함)");
    private static final Pattern ADJECTIVE = Pattern.compile("(.*[있없많적좋넓높낮깊맑밝])(?:[은는] (?:곳|데|장소)|음)");

    private RecommendationLines() {}

    /** @param guide 넓히기를 물을 수 있을 때만 넓힐 반경이 들어 있다. 위치로 찾지 않았으면 null */
    static List<DialogueCut> execute(
            RecommendationSelection selection,
            LocationGuide guide,
            JudgmentStandard standard
    ) {
        List<DialogueCut> lines = result(selection, guide);
        if (standard == JudgmentStandard.GENERAL || selection.recommended().isEmpty()) return lines;
        return Stream.concat(lines.stream(), Stream.of(LiliFixedLines.line(Line.CHECK_BODY_CONDITION))).toList();
    }

    private static List<DialogueCut> result(
            RecommendationSelection selection,
            LocationGuide guide
    ) {
        boolean canWiden = guide != null && guide.widerRadiusMeters() != null;
        int count = selection.recommended().size();
        if (count > 0 && selection.conditions().isEmpty()) {
            return Stream.concat(
                    Stream.of(LiliFixedLines.line(Line.RECOMMENDATION_READY)),
                    canWiden ? Stream.of(LiliFixedLines.filled(Line.FEW_RESULTS_WIDEN, values(guide, count))) : Stream.empty()
            ).toList();
        }
        if (selection.isFull()) {
            return List.of(LiliFixedLines.filled(Line.CONFIRMED, Map.of("said", said(selection.conditions()), "count", String.valueOf(count))));
        }
        if (count > 0) return List.of(LiliFixedLines.filled(canWiden ? Line.FEW_CONFIRMED_WIDEN : Line.FEW_CONFIRMED, values(guide, count)));
        boolean nothingToOffer = !canWiden && selection.unconfirmed().isEmpty();
        return List.of(nothingToOffer ? LiliFixedLines.line(Line.NO_PLACE_MEETS_CONDITIONS)
                : LiliFixedLines.filled(Line.NONE_CONFIRMED, values(guide, count)));
    }

    private static Map<String, String> values(
            LocationGuide guide,
            int count
    ) {
        return Map.of(
                "within", guide == null ? "찾아본 곳 중에는" : guide.range() + " 안에는",
                "range", guide == null ? "" : guide.range(),
                "wider", guide == null || guide.widerRadiusMeters() == null ? "" : guide.widerRange(),
                "count", String.valueOf(count)
        );
    }

    private static String said(List<String> conditions) {
        if (conditions.size() > 1) return "말한 조건이 모두";
        Matcher hada = HADA.matcher(conditions.get(0));
        if (hada.matches()) return hada.group(1) + "하다고";
        Matcher adjective = ADJECTIVE.matcher(conditions.get(0));
        return adjective.matches() ? adjective.group(1) + "다고" : "말한 조건이";
    }
}
