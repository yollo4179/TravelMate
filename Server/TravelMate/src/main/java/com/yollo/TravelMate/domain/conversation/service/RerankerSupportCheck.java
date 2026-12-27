package com.yollo.TravelMate.domain.conversation.service;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.ai.rerank.base.RerankClient;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;

/**
 * LLM이 충족이라고 고른 문장이 정말 그 조건을 말하는지 리랭커로 한 번 더 본다.
 * LLM은 "쉼터를 이용할 수 있다"만 보고도 조용하다고 판정할 때가 있어, 관계없는 문장뿐이면 근거 없음으로 바꾼다.
 */
@Component
public class RerankerSupportCheck implements SupportCheckStrategy {
    private final RerankClient reranker;
    private final double minScore;

    public RerankerSupportCheck(
            RerankClient reranker,
            @Value("${travelmate.conversation.judgment.min-support-score:0.01}") double minScore
    ) {
        this.reranker = reranker;
        this.minScore = minScore;
    }

    @Override
    public boolean supports(SupportCheckMethod method) {
        return method == SupportCheckMethod.RERANKER;
    }

    /** 남은 근거는 조건과 가까운 순서로 둔다. 추천 이유의 첫 줄에 쓴다. */
    @Override
    public List<JudgedPlace> execute(List<JudgedPlace> places) {
        Map<String, Map<String, Float>> related = related(places,
                (place, condition) -> condition.supports().stream().map(Sentence::text).toList());
        return places.stream().map(place -> place.recheckedMet(condition -> checked(condition, related.get(condition.text())))).toList();
    }

    /** 충족한 조건마다, 장소에서 뽑은 문장 가운데 그 조건을 말하는 것과 그 점수. */
    Map<String, Map<String, Float>> related(
            List<JudgedPlace> places,
            BiFunction<JudgedPlace, Condition, List<String>> textsOf
    ) {
        Map<String, Set<String>> texts = new LinkedHashMap<>();
        places.forEach(place -> place.met().forEach(condition ->
                texts.computeIfAbsent(condition.text(), text -> new LinkedHashSet<>()).addAll(textsOf.apply(place, condition))));
        return texts.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, entry -> related(entry.getKey(), List.copyOf(entry.getValue()))));
    }

    /** 문턱을 넘지 못했어도 충족했다는 근거 가운데 그 조건과 가장 가까운 문장. */
    Optional<Sentence> closest(List<Condition> conditions) {
        return conditions.stream().flatMap(condition -> reranker.rerank(condition.text(), condition.supports(), Sentence::text).stream())
                .max(Comparator.comparing(RerankClient.Scored::score)).map(RerankClient.Scored::candidate);
    }

    private Map<String, Float> related(
            String condition,
            List<String> texts
    ) {
        if (texts.isEmpty()) return Map.of();
        return reranker.rerank(condition, texts, Function.identity()).stream().filter(scored -> scored.score() >= minScore)
                .collect(Collectors.toMap(RerankClient.Scored::candidate, RerankClient.Scored::score));
    }

    private static Condition checked(
            Condition condition,
            Map<String, Float> related
    ) {
        List<Sentence> supports = condition.supports().stream().filter(sentence -> related.containsKey(sentence.text()))
                .sorted(Comparator.comparing((Sentence sentence) -> related.get(sentence.text())).reversed()).toList();
        return supports.isEmpty() ? Condition.unknown(condition.text()) : new Condition(condition.text(), Verdict.MET, supports, List.of());
    }
}
