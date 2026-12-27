package com.yollo.TravelMate.domain.conversation.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import jakarta.annotation.PreDestroy;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 몸 상태나 돌봄이 필요한 사람을 말했는지 보고, 말했으면 그 상태를 장소에 필요한 점으로 바꾼 검색 문장을 받는다.
 * 라우터 프롬프트에 넣으면 몸 상태를 말하지 않은 질문의 검색 문장과 판정 입력까지 달라지므로 따로 묻는다.
 */
@Component
public class BodyCondition {
    private static final Logger log = LoggerFactory.getLogger(BodyCondition.class);
    private static final int CALLS = 2;
    private final LiliTurns lili;
    private final ObjectMapper mapper;
    private final boolean enabled;
    private final ExecutorService calls = Executors.newFixedThreadPool(CALLS);

    public BodyCondition(
            LiliTurns lili,
            ObjectMapper mapper,
            @Value("${travelmate.conversation.body-condition.enabled:false}") boolean enabled
    ) {
        this.lili = lili;
        this.mapper = mapper;
        this.enabled = enabled;
    }

    @PreDestroy
    void shutdown() {
        calls.shutdownNow();
    }

    /**
     * 위치를 나누는 동안 함께 묻도록 바로 돌아온다. 결과는 바꾼 검색 문장이고, 말하지 않았거나 껐으면 비어 있다.
     *
     * @param query 라우터가 만든 검색어
     */
    CompletableFuture<Optional<String>> start(
            ConversationRequest request,
            String query
    ) {
        if (!enabled) return CompletableFuture.completedFuture(Optional.empty());
        var context = ObservationContext.capture();
        return CompletableFuture.supplyAsync(() -> {
            try (var scope = ObservationContext.open(context)) {
                return searchQuery(request, query);
            }
        }, calls);
    }

    private Optional<String> searchQuery(
            ConversationRequest request,
            String query
    ) {
        var input = mapper.createObjectNode().put("message", request.message()).put("searchQuery", query);
        JsonNode answer = lili.answer(
                LiliTurns.Stage.BODY_CONDITION,
                LiliPrompts.Prompt.BODY_CONDITION,
                request,
                input,
                LiliTurnContract.BODY_CONDITION_NAME,
                LiliTurnContract.bodyConditionSchema()
        );
        if (answer.path("person").isNull()) return Optional.empty();
        String changed = answer.path("search_query").asText("").strip();
        if (changed.isEmpty()) log.warn("몸 상태를 말했지만 바꾼 검색 문장이 없어 원래 문장으로 찾음");
        return Optional.of(changed.isEmpty() ? query : changed);
    }
}
