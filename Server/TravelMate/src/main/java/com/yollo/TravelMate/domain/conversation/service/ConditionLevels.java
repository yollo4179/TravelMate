package com.yollo.TravelMate.domain.conversation.service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;

import jakarta.annotation.PreDestroy;

/** 이미 뽑은 조건을 꼭 필요한 것과 있으면 좋은 것으로 나누고, 말한 장소 종류를 읽는다. 결과는 이 요청에서만 쓴다. */
@Component
public class ConditionLevels {
    /** 추천 작업은 둘까지 함께 돈다. 늦어서 버린 호출이 남아 있어도 다음 호출이 돌 자리를 둔다. */
    private static final int MAX_CALLS = 4;
    private static final long IDLE_SECONDS = 60;
    /** 틀리면 갈 수 없는 조건이라 LLM이 뭐라고 답하든 꼭 필요한 것으로 본다. */
    private static final Pattern ALWAYS_MUST = Pattern.compile(
            "휠체어|유모차|유아차|계단|반려|애완|강아지|고양이|실내|연령|나이\\s*제한|\\d+\\s*(?:세|살)\\s*(?:이상|이하|미만|부터|까지)");
    private final LiliTurns lili;
    private final PlaceTypes types;
    private final ObjectMapper mapper;
    private final Duration timeout;
    private final ExecutorService calls = new ThreadPoolExecutor(0, MAX_CALLS, IDLE_SECONDS, TimeUnit.SECONDS, new SynchronousQueue<>());

    public enum Level { MUST, PREFER }

    public enum Kind {
        ACCESS(Level.MUST),
        AGE(Level.MUST),
        INDOOR(Level.MUST),
        MOOD(Level.PREFER),
        COMPANION(Level.PREFER),
        ACTIVITY(Level.PREFER),
        /** 정해진 것이 없어 LLM의 답을 따른다. */
        OTHER(null);

        private final Level fixed;

        Kind(Level fixed) {
            this.fixed = fixed;
        }
    }

    /**
     * @param levels 조건 문구마다 정한 단계
     * @param placeTypes 사용자가 직접 말한 장소 종류. 말하지 않았으면 비어 있다
     * @param excludedPlaceTypes 빼 달라고 한 장소 종류
     */
    public record Split(
            Map<String, Level> levels,
            List<String> placeTypes,
            List<String> excludedPlaceTypes
    ) {}

    public ConditionLevels(
            LiliTurns lili,
            PlaceTypes types,
            ObjectMapper mapper,
            @Value("${travelmate.conversation.partly-confirmed.timeout:5s}") Duration timeout
    ) {
        this.lili = lili;
        this.types = types;
        this.mapper = mapper;
        this.timeout = timeout;
    }

    @PreDestroy
    void shutdown() {
        calls.shutdownNow();
    }

    /** 바로 돌아온다. 실패하거나, 형식이 틀리거나, 늦으면 예외로 끝난다. */
    CompletableFuture<Split> start(
            String message,
            List<String> conditions
    ) {
        var context = ObservationContext.capture();
        // 늦어도 이미 보낸 호출은 청구되므로 끊지 않고 끝까지 두어 실제 비용이 기록에 들어가게 한다.
        return CompletableFuture.supplyAsync(() -> {
            try (var scope = ObservationContext.open(context)) {
                return split(message, conditions);
            }
        }, calls).orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private Split split(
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
        var split = new Split(
                IntStream.range(0, conditions.size()).boxed()
                        .collect(Collectors.toMap(conditions::get, index -> level(conditions.get(index), answers.get(index + 1)))),
                types.spoken(texts(answer.path("placeTypes")), message).stream().filter(type -> !excluded.contains(type)).toList(),
                excluded
        );
        record(split, answer);
        return split;
    }

    static Level level(
            String condition,
            JsonNode answer
    ) {
        if (ALWAYS_MUST.matcher(condition).find()) return Level.MUST;
        Kind kind = Kind.valueOf(answer.path("kind").asText());
        return kind.fixed == null ? Level.valueOf(answer.path("level").asText()) : kind.fixed;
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
