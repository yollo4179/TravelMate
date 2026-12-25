package com.yollo.TravelMate.domain.conversation.pipeline;

import java.util.UUID;
import java.util.function.Consumer;
import com.yollo.TravelMate.domain.conversation.data.ConversationStreamEvent;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;

/** How one conversation turn is handled; versions stay side by side so they can be compared on the same cases. */
public interface ConversationRoutingModule {
    enum Version {
        SINGLE_LLM_V1,   // Pre-retrieve places for every message and let one model answer or call any tool.
        LILI_ROUTER_V1   // LiLi replies first without evidence and picks a branch; search and plans run as jobs.
    }

    /**
     * 처리할 대화 한 턴.
     *
     * @param userUid  요청한 사용자
     * @param turnKey  같은 턴의 중복 요청을 막는 멱등 키
     * @param request  사용자 요청
     * @param progress 스트리밍 턴이면 진행 이벤트를 받을 곳. 응답 전체를 기다리는 호출이면 null
     */
    record Turn(
            String userUid,
            UUID turnKey,
            ConversationRequest request,
            Consumer<ConversationStreamEvent> progress
    ) {
        /** 스트리밍하지 않는 턴. */
        public Turn(String userUid, UUID turnKey, ConversationRequest request) {
            this(userUid, turnKey, request, null);
        }
    }

    boolean supports(Version version);

    ConversationResponse execute(Turn turn);
}
