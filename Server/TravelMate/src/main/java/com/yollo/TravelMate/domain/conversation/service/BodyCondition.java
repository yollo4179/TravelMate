package com.yollo.TravelMate.domain.conversation.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.RemainingWish;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 보통 방문자보다 걷기, 서 있기, 계단, 이동이 힘든 사람이 함께 가는지 보고, 그렇다면 말을 몸 상태와 나머지 바람으로 나눈다.
 * 라우터 프롬프트에 넣으면 몸 상태를 말하지 않은 질문의 검색 문장까지 달라지므로 따로 묻는다.
 */
@Component
public class BodyCondition {
    private static final int CALLS = 2;
    /** 몸 상태를 빼면 바람이 남지 않는 말. 빈 문장으로는 판정할 수 없다. */
    private static final String ANY_PLACE = "갈 만한 곳 알려줘";
    private final LiliTurns lili;
    private final ObjectMapper mapper;
    private final boolean enabled;
    private final Duration timeout;
    private final ExecutorService calls = Executors.newFixedThreadPool(CALLS);

    public BodyCondition(
            LiliTurns lili,
            ObjectMapper mapper,
            @Value("${travelmate.conversation.body-condition.enabled:false}") boolean enabled,
            @Value("${travelmate.conversation.body-condition.timeout:5s}") Duration timeout
    ) {
        this.lili = lili;
        this.mapper = mapper;
        this.enabled = enabled;
        this.timeout = timeout;
    }

    /** @param rest 이동이 힘든 사람이 함께 가면 몸 상태를 뺀 나머지 바람, 아니면 null */
    record Checked(RemainingWish rest) {
        static final Checked NONE = new Checked(null);
    }

    @PreDestroy
    void shutdown() {
        calls.shutdownNow();
    }

    /**
     * 위치를 나누는 동안 함께 묻도록 바로 돌아온다. 실패하거나 제한 시간을 넘기면 예외로 끝난다.
     *
     * @param query 라우터가 만든 검색어
     */
    CompletableFuture<Checked> start(
            ConversationRequest request,
            String query
    ) {
        if (!enabled) return CompletableFuture.completedFuture(Checked.NONE);
        var context = ObservationContext.capture();
        return CompletableFuture.supplyAsync(() -> {
            try (var scope = ObservationContext.open(context)) {
                return check(request, query);
            }
        }, calls).orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private Checked check(
            ConversationRequest request,
            String query
    ) {
        JsonNode answer = lili.answer(
                LiliTurns.Stage.BODY_CONDITION,
                LiliPrompts.Prompt.BODY_CONDITION,
                request,
                mapper.createObjectNode().put("message", request.message()).put("searchQuery", query),
                LiliTurnContract.BODY_CONDITION_NAME,
                LiliTurnContract.bodyConditionSchema()
        );
        if (!answer.path("hard_to_move").asBoolean()) return Checked.NONE;
        return new Checked(new RemainingWish(
                textOr(answer.path("rest_message"), ANY_PLACE),
                textOr(answer.path("rest_query"), ANY_PLACE)
        ));
    }

    private static String textOr(
            JsonNode answered,
            String fallback
    ) {
        String text = answered.isNull() ? "" : answered.asText().strip();
        return text.isEmpty() ? fallback : text;
    }
}
