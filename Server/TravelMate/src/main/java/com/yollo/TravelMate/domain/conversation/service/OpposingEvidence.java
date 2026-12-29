package com.yollo.TravelMate.domain.conversation.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;

import lombok.RequiredArgsConstructor;

/** 확인하지 못한 조건과 반대되는 문장이 있는지 묻는다. 판정에는 질문과 가까운 조각만 갔으므로 장소의 설명과 후기를 모두 읽힌다. */
@Component
@RequiredArgsConstructor
public class OpposingEvidence {
    private final LiliTurns lili;
    private final PlaceSemanticSearchClient search;
    private final ObjectMapper mapper;

    public enum Opposite { YES, NO }

    /** @param conditions 반대되는 문장을 찾을 조건 */
    record Asked(
            long placeId,
            String name,
            List<String> conditions
    ) {}

    private record Read(
            Asked asked,
            List<String> sentences
    ) {}

    /**
     * 반대되는 문장이 있는 장소. 원문을 읽지 못하거나 답이 약속과 다르면 예외를 던진다.
     *
     * @param unusable 장소마다 근거로 쓰지 않을 문장을 찾는 규칙
     */
    Set<Long> execute(
            List<Asked> places,
            Map<Long, Pattern> unusable
    ) {
        Map<Long, List<String>> texts = search.placeTexts(places.stream().map(Asked::placeId).toList());
        List<Read> read = places.stream().map(place -> new Read(place, sentences(place.placeId(), texts, unusable.get(place.placeId())))).toList();
        var input = mapper.createObjectNode();
        var views = input.putArray("places");
        read.forEach(place -> views.add(view(place)));
        JsonNode answer = lili.answer(
                LiliTurns.Stage.OPPOSING_EVIDENCE,
                LiliPrompts.Prompt.OPPOSING_EVIDENCE,
                new ConversationRequest("", null, List.of()),
                input,
                LiliTurnContract.OPPOSING_EVIDENCE_NAME,
                LiliTurnContract.opposingEvidenceSchema(places.size())
        );
        ObservationContext.record(ObservationContext.Event.OPPOSING_EVIDENCE, answer);
        return opposed(read, answer);
    }

    private static List<String> sentences(
            long placeId,
            Map<Long, List<String>> texts,
            Pattern unusable
    ) {
        List<String> found = texts.getOrDefault(placeId, List.of()).stream()
                .map(RecommendationEvidence::split).flatMap(Collection::stream).distinct()
                .filter(sentence -> unusable == null || !unusable.matcher(sentence).find()).toList();
        if (found.isEmpty()) throw new IllegalStateException("반대 근거를 찾을 원문이 없습니다: placeId=" + placeId);
        return found;
    }

    private ObjectNode view(Read place) {
        var node = mapper.createObjectNode().put("placeId", place.asked().placeId()).put("name", place.asked().name());
        numbered(node, "conditions", place.asked().conditions());
        numbered(node, "sentences", place.sentences());
        return node;
    }

    private static void numbered(
            ObjectNode node,
            String field,
            List<String> texts
    ) {
        var array = node.putArray(field);
        IntStream.range(0, texts.size()).forEach(index -> array.addObject().put("id", index + 1).put("text", texts.get(index)));
    }

    /** 장소를 빠뜨리거나 없는 번호를 댄 답은 믿을 수 없다. */
    private static Set<Long> opposed(
            List<Read> places,
            JsonNode answer
    ) {
        Map<Long, JsonNode> answers = StreamSupport.stream(answer.path("places").spliterator(), false)
                .collect(Collectors.toMap(place -> place.path("placeId").asLong(), place -> place.path("opposes")));
        boolean valid = places.stream().allMatch(place -> answers.containsKey(place.asked().placeId())
                && StreamSupport.stream(answers.get(place.asked().placeId()).spliterator(), false)
                        .allMatch(each -> each.path("condition").asInt() <= place.asked().conditions().size() && each.path("sentence").asInt() <= place.sentences().size()));
        if (!valid) throw new IllegalArgumentException("반대 근거 답이 물은 장소나 문장과 맞지 않습니다.");
        return answers.entrySet().stream()
                .filter(entry -> StreamSupport.stream(entry.getValue().spliterator(), false)
                        .anyMatch(each -> Opposite.valueOf(each.path("opposite").asText()) == Opposite.YES))
                .map(Map.Entry::getKey).collect(Collectors.toSet());
    }
}
