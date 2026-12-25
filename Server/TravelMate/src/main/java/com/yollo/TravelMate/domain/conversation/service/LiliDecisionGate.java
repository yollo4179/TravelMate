package com.yollo.TravelMate.domain.conversation.service;

import java.util.Optional;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationRoutingModule;

/**
 * A server check on LiLi's decision that can end the turn with her prepared line before any branch runs. Each gate
 * reads facts LiLi cannot know for sure (what the place data holds, where the app's range is) from the data.
 */
public interface LiliDecisionGate {
    /** Empty when the decision passes; the router lets at most one gate stop a turn. */
    Optional<ConversationResponse> stop(
            ConversationRoutingModule.Turn turn,
            LiliTurns.Decision decision
    );
}
