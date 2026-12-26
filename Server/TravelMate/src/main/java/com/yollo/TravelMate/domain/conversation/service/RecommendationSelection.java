package com.yollo.TravelMate.domain.conversation.service;

import java.util.Comparator;
import java.util.List;

import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;

/**
 * 판정한 장소에서 추천할 곳을 고른다. 모자라도 채우지 않고, 맞지 않는 곳은 어디에도 넣지 않는다.
 *
 * @param conditions 사용자가 말한 조건. 위치만 말했으면 비어 있다
 * @param recommended 원래 순위대로 최대 3곳
 * @param unconfirmed 확인된 곳이 하나도 없을 때 사용자가 고르면 보여 줄 최대 3곳
 */
record RecommendationSelection(
        List<String> conditions,
        List<JudgedPlace> recommended,
        List<JudgedPlace> unconfirmed
) {

    /** 확인하지 못한 장소를 보여 주는 순서. */
    private enum Uncertainty {
        PARTLY_MET,
        CONFLICTING,
        NO_EVIDENCE;

        private static Uncertainty of(JudgedPlace place) {
            if (place.has(Verdict.MET)) return PARTLY_MET;
            return place.has(Verdict.CONFLICTING) ? CONFLICTING : NO_EVIDENCE;
        }
    }

    static RecommendationSelection of(List<JudgedPlace> judged) {
        List<String> conditions = judged.stream().flatMap(place -> place.conditions().stream()).map(Condition::text).distinct().toList();
        // 근거 문장이 하나도 없으면 판정하지 않아 조건을 모르는 것이지, 바라는 점이 없는 것이 아니다.
        boolean nothingAsked = conditions.isEmpty() && judged.stream().anyMatch(place -> !place.place().sentences().isEmpty());
        List<JudgedPlace> recommended = first(judged.stream().filter(place -> nothingAsked || confirmed(place)).toList());
        List<JudgedPlace> unconfirmed = recommended.isEmpty()
                ? first(judged.stream().filter(place -> !place.has(Verdict.UNMET)).sorted(Comparator.comparing(Uncertainty::of)).toList())
                : List.of();
        return new RecommendationSelection(conditions, recommended, unconfirmed);
    }

    boolean isFull() {
        return recommended.size() == RecommendationJudge.RECOMMENDED_PLACES;
    }

    private static boolean confirmed(JudgedPlace place) {
        return !place.conditions().isEmpty() && place.conditions().stream().allMatch(condition -> condition.verdict() == Verdict.MET);
    }

    private static List<JudgedPlace> first(List<JudgedPlace> places) {
        return places.stream().limit(RecommendationJudge.RECOMMENDED_PLACES).toList();
    }
}
