package com.yollo.TravelMate.domain.conversation.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.RemainingWish;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 몸 상태를 말한 질문이면 추천 대신 안내하도록 나머지 바람을 나눠 둔다. 휠체어와 유모차만 말했으면 안내하지 않는다. */
@Component
public class BodyGuide {
    private final LiliTurns lili;
    private final ObjectMapper mapper;
    private final RetriedCalls calls;
    private final boolean enabled;

    public BodyGuide(
            LiliTurns lili,
            ObjectMapper mapper,
            RetriedCalls calls,
            @Value("${travelmate.conversation.body-guide.enabled:false}") boolean enabled
    ) {
        this.lili = lili;
        this.mapper = mapper;
        this.calls = calls;
        this.enabled = enabled;
    }

    /** 보통 방문자보다 걷기, 서 있기, 계단, 이동이 힘든 사람이 함께 가는가. */
    enum MobilityNeed {
        NONE,
        /** 휠체어나 유모차만 말했다. 자료에 직접 적혀 있어 추천한다. */
        WHEELCHAIR_OR_STROLLER,
        /** 그 밖의 몸 상태. 맞는 곳인지 자료로 확인할 수 없어 안내한다. */
        OTHER
    }

    /**
     * @param query 라우터가 만든 검색어
     * @return 안내할 질문이면 몸 상태를 뺀 나머지 바람
     */
    CompletableFuture<Optional<RemainingWish>> start(
            ConversationRequest request,
            String query
    ) {
        return enabled ? calls.start(() -> check(request, query)) : CompletableFuture.completedFuture(Optional.empty());
    }

    private Optional<RemainingWish> check(
            ConversationRequest request,
            String query
    ) {
        JsonNode answer = lili.answer(
                LiliTurns.Stage.BODY_CONDITION,
                LiliPrompts.Prompt.BODY_GUIDE,
                request,
                mapper.createObjectNode().put("message", request.message()).put("searchQuery", query),
                LiliTurnContract.BODY_GUIDE_NAME,
                LiliTurnContract.bodyGuideSchema()
        );
        if (MobilityNeed.valueOf(answer.path("mobility").asText()) != MobilityNeed.OTHER) return Optional.empty();
        return Optional.of(RemainingWish.of(answer, RemainingWish.ANY_PLACE));
    }
}
