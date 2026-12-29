package com.yollo.TravelMate.domain.conversation.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.RemainingWish;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import java.util.concurrent.CompletableFuture;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 보통 방문자보다 걷기, 서 있기, 계단, 이동이 힘든 사람이 함께 가는지 보고, 그렇다면 말을 몸 상태와 나머지 바람으로 나눈다.
 * 라우터 프롬프트에 넣으면 몸 상태를 말하지 않은 질문의 검색 문장까지 달라지므로 따로 묻는다.
 */
@Component
public class BodyCondition {
    private final LiliTurns lili;
    private final ObjectMapper mapper;
    private final RetriedCalls calls;
    private final boolean enabled;

    public BodyCondition(
            LiliTurns lili,
            ObjectMapper mapper,
            RetriedCalls calls,
            @Value("${travelmate.conversation.body-condition.enabled:false}") boolean enabled
    ) {
        this.lili = lili;
        this.mapper = mapper;
        this.calls = calls;
        this.enabled = enabled;
    }

    /** 앞에서 말한 사람과 그대로 가는가. */
    enum Company {
        SAME_OR_UNSAID,
        /** 다른 사람과 가거나 혼자 간다고 했다. */
        CHANGED
    }

    /** 보통 방문자보다 이동이 힘든 사람이 함께 가는가. */
    enum HardToMove {
        NO,
        /** 몸 상태로도, 다른 뜻으로도 읽힌다. */
        MAYBE,
        YES
    }

    /** @param rest 이동이 힘든 사람이 함께 가면 몸 상태를 뺀 나머지 바람, 아니면 null */
    record Checked(RemainingWish rest) {
        static final Checked NONE = new Checked(null);
    }

    /**
     * 위치를 나누는 동안 함께 묻도록 바로 돌아온다. 실패하거나 제한 시간을 넘기면 예외로 끝난다.
     *
     * @param query 라우터가 만든 검색어
     * @param narrowedBefore 앞 추천에서 다닐 수 있다고 적힌 곳만 찾았는가. 다른 사람과 간다고 하기 전까지 이어진다
     */
    CompletableFuture<Checked> start(
            ConversationRequest request,
            String query,
            boolean narrowedBefore
    ) {
        return enabled
                ? calls.start(() -> check(request, query, narrowedBefore))
                : CompletableFuture.completedFuture(Checked.NONE);
    }

    private Checked check(
            ConversationRequest request,
            String query,
            boolean narrowedBefore
    ) {
        var input = mapper.createObjectNode().put("message", request.message()).put("searchQuery", query);
        if (narrowedBefore) input.put("hardToMoveBefore", true);
        JsonNode answer = lili.answer(
                LiliTurns.Stage.BODY_CONDITION,
                LiliPrompts.Prompt.BODY_CONDITION,
                request,
                input,
                LiliTurnContract.BODY_CONDITION_NAME,
                LiliTurnContract.bodyConditionSchema()
        );
        boolean hardToMove = HardToMove.valueOf(answer.path("hard_to_move").asText()) != HardToMove.NO;
        boolean staysNarrowed = narrowedBefore && Company.valueOf(answer.path("company").asText()) != Company.CHANGED;
        if (!hardToMove && !staysNarrowed) return Checked.NONE;
        // 이어지는 말에는 몸 상태가 없으므로, 나눠 적지 않았으면 이번 말을 그대로 쓴다.
        return new Checked(RemainingWish.of(answer, hardToMove ? RemainingWish.ANY_PLACE : new RemainingWish(request.message(), query)));
    }
}
