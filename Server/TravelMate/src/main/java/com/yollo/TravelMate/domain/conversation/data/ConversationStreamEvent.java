package com.yollo.TravelMate.domain.conversation.data;

import com.fasterxml.jackson.databind.JsonNode;

public record ConversationStreamEvent(Type type, JsonNode payload) {
    public enum Type { STATUS, RESULT, ANSWER_DELTA, COMPLETE, ERROR }
    public enum Phase { ACCEPTED, SELECTING, SEARCHING, EXPLAINING }
}
