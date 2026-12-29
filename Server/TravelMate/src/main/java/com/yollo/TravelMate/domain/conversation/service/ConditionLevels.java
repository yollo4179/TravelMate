package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;

/** 이미 뽑은 조건을 따로 확인할 부분으로 나눠 꼭 필요한 것과 있으면 좋은 것을 가르고, 말한 장소 종류를 읽는다. 결과는 이 요청에서만 쓴다. */
@Component
public class ConditionLevels {
    /** 틀리면 갈 수 없는 조건이라 LLM이 뭐라고 답하든 꼭 필요한 것으로 본다. */
    private static final Pattern ALWAYS_MUST = Pattern.compile(
            "휠체어|유모차|유아차|계단|반려|애완|강아지|고양이|실내|연령|나이\\s*제한|\\d+\\s*(?:세|살)\\s*(?:이상|이하|미만|부터|까지)");
    private static final Pattern NOT_LETTERS = Pattern.compile("[^\\p{L}\\p{N}]+");
    private final LiliTurns lili;
    private final PlaceTypes types;
    private final ObjectMapper mapper;

    public enum Level { MUST, PREFER }

    /** 부분이 바람에서 나왔는지 사정에서 나왔는지. */
    public enum Basis { WISH, SITUATION }

    public enum Role {
        WANTED,
        /** 그래도 괜찮다고 허락한 말. 조건으로 세지 않는다. */
        ALLOWED,
        /** 종류만 말한 조건. 표로 확인하므로 글에서 근거를 찾지 않는다. */
        PLACE_TYPE
    }

    /**
     * @param said 질문에서 이 부분이 나온 말
     * @param basis 사정을 말한 것이면 text는 거기서 필요한 조건으로 바꿔 읽은 것이다
     * @param text 근거와 견줄 조건
     * @param label 화면에 보일 짧은 이름표
     */
    public record Part(
            String said,
            Basis basis,
            String text,
            String label,
            Level level
    ) {}

    /**
     * @param parts 조건 문구마다 나눈 부분. 조건으로 세지 않는 문구는 비어 있다
     * @param missesMust 뽑은 조건에 없어서 확인하지 못한 필수 조건이 있는지
     * @param placeTypes 사용자가 직접 말한 장소 종류. 말하지 않았으면 비어 있다
     * @param excludedPlaceTypes 빼 달라고 한 장소 종류
     */
    public record Split(
            Map<String, List<Part>> parts,
            boolean missesMust,
            List<String> placeTypes,
            List<String> excludedPlaceTypes
    ) {}

    public ConditionLevels(
            LiliTurns lili,
            PlaceTypes types,
            ObjectMapper mapper
    ) {
        this.lili = lili;
        this.types = types;
        this.mapper = mapper;
    }

    /** 부르지 못했거나 답이 약속과 다르면 예외를 던진다. */
    Split execute(
            String message,
            List<String> conditions
    ) {
        var input = mapper.createObjectNode().put("message", message);
        var numbered = input.putArray("conditions");
        IntStream.range(0, conditions.size()).forEach(index -> numbered.addObject().put("id", index + 1).put("text", conditions.get(index)));
        input.set("placeTypeTable", mapper.valueToTree(types.words()));
        JsonNode answer = lili.answer(
                LiliTurns.Stage.CONDITION_LEVELS,
                LiliPrompts.Prompt.CONDITION_LEVELS,
                new ConversationRequest("", null, List.of()),
                input,
                LiliTurnContract.CONDITION_LEVELS_NAME,
                LiliTurnContract.conditionLevelsSchema(conditions.size(), types.words().keySet())
        );
        // 번호가 겹치거나 빠지면 toMap이나 아래 확인에서 실패한다.
        Map<Integer, JsonNode> answers = StreamSupport.stream(answer.path("conditions").spliterator(), false)
                .collect(Collectors.toMap(entry -> entry.path("id").asInt(), Function.identity()));
        if (answers.size() != conditions.size()) throw new IllegalArgumentException("모든 조건을 한 번씩 답하지 않았습니다.");
        List<String> excluded = texts(answer.path("excludedPlaceTypes"));
        List<String> spoken = types.spoken(texts(answer.path("placeTypes")), message).stream().filter(type -> !excluded.contains(type)).toList();
        Set<String> typeWords = spoken.stream().flatMap(type -> types.words().get(type).stream()).collect(Collectors.toSet());
        boolean typeIsChecked = !spoken.isEmpty() || !excluded.isEmpty();
        var split = new Split(
                IntStream.range(0, conditions.size()).boxed()
                        .collect(Collectors.toMap(conditions::get, index -> parts(message, conditions.get(index), answers.get(index + 1), typeIsChecked).stream()
                                // "공원"처럼 종류만 남은 부분은 표로 확인하므로 글에서 찾지 않는다.
                                .filter(part -> !typeWords.contains(part.text())).toList())),
                !answer.path("missedMusts").isEmpty(),
                spoken,
                excluded
        );
        record(split, answer);
        return split;
    }

    static List<Part> parts(
            String message,
            String condition,
            JsonNode answer,
            boolean typeIsChecked
    ) {
        Role role = Role.valueOf(answer.path("role").asText());
        if (role == Role.ALLOWED || role == Role.PLACE_TYPE && typeIsChecked) return List.of();
        // 표에 없는 종류는 확인할 길이 없으므로, 확인하지 못한 조건으로 남겨 알린다.
        if (role == Role.PLACE_TYPE) return List.of(new Part(condition, Basis.WISH, condition, condition, level(condition, Level.PREFER)));
        List<Part> parts = StreamSupport.stream(answer.path("parts").spliterator(), false).map(part -> {
            String said = part.path("said").asText();
            String text = part.path("text").asText().strip();
            // shortcut: 옮긴 말이 질문에 있는지만 본다. text와 label이 그 말에서 벗어났는지는 코드로 알 수 없어, 벗어난 답이 보이면 뜻을 견주는 확인이 필요하다.
            if (!isFrom(said, message) && !isFrom(said, condition)) throw new IllegalArgumentException("질문에 없는 부분을 만들었습니다.");
            return new Part(said, Basis.valueOf(part.path("basis").asText()), text, part.path("label").asText().strip(), level(said + " " + text, Level.valueOf(part.path("level").asText())));
        }).toList();
        if (parts.isEmpty()) throw new IllegalArgumentException("바란 조건을 나누지 않았습니다.");
        // 나누면서 "휠체어" 같은 말이 사라졌으면 어느 부분인지 알 수 없으므로 모두 필수로 본다.
        boolean lostFixedMust = ALWAYS_MUST.matcher(condition).find()
                && parts.stream().noneMatch(part -> ALWAYS_MUST.matcher(part.said() + " " + part.text()).find());
        return lostFixedMust ? parts.stream().map(part -> new Part(part.said(), part.basis(), part.text(), part.label(), Level.MUST)).toList() : parts;
    }

    private static Level level(
            String words,
            Level answered
    ) {
        return ALWAYS_MUST.matcher(words).find() ? Level.MUST : answered;
    }

    private static boolean isFrom(
            String said,
            String source
    ) {
        String letters = NOT_LETTERS.matcher(said).replaceAll("");
        return !letters.isEmpty() && NOT_LETTERS.matcher(source).replaceAll("").contains(letters);
    }

    private void record(
            Split split,
            JsonNode answer
    ) {
        var event = mapper.createObjectNode();
        event.set("answer", answer);
        event.set("split", mapper.valueToTree(split));
        ObservationContext.record(ObservationContext.Event.CONDITION_LEVELS, event);
    }

    private static List<String> texts(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).distinct().toList();
    }
}
