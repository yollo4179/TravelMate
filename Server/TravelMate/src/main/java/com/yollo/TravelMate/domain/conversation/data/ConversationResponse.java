package com.yollo.TravelMate.domain.conversation.data;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Builder;

@Builder(toBuilder = true)
public record ConversationResponse(
        ResultType type,
        JsonNode data,
        String message,
        List<Citation> citations,
        Termination termination,
        int modelTurns,
        List<ToolObservation> toolResults,
        String requestId,
        String turnId,
        String conversationId,
        String primaryResultId,
        MessageSource messageSource,
        ConversationIntent intent,
        CharacterEmotion emotion,
        List<JsonNode> items,
        List<DialogueCut> dialogue,
        List<String> choices,
        List<PlaceNote> placeNotes,
        LocationGuide location,
        Unconfirmed unconfirmed,
        PartlyConfirmed partlyConfirmed,
        AccessGuide accessGuide,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<SearchOption> nextSearches
) {
    public ConversationResponse {
        emotion = emotion == null ? CharacterEmotion.NEUTRAL : emotion;
        intent = intent == null ? ConversationIntent.CONVERSATION : intent;
        // message/emotion stay the first cut so clients that read one line keep working.
        if (dialogue == null || dialogue.isEmpty()) {
            dialogue = message == null || message.isBlank() ? List.of() : List.of(new DialogueCut(message, emotion));
        }
        dialogue = List.copyOf(dialogue);
        choices = choices == null ? List.of() : List.copyOf(choices);
        nextSearches = nextSearches == null ? List.of() : List.copyOf(nextSearches);
        placeNotes = placeNotes == null ? List.of() : List.copyOf(placeNotes);
        // Preserve authoritative legacy data, while all candidate/plan consumers use arrays.
        items = List.copyOf(items == null ? itemsOf(type, data) : items);
    }

    public static List<JsonNode> itemsOf(
            ResultType type,
            JsonNode data
    ) {
        if (data == null || data.isNull()) return List.of();
        if (data.isArray()) return java.util.stream.StreamSupport.stream(data.spliterator(), false).toList();
        return type == ResultType.DRAFT ? List.of(data) : List.of();
    }

    public enum ResultType { TEXT, PLACES, PLANNING_JOB, RECOMMENDATION_JOB, DRAFT, ERROR }
    public enum Termination { COMPLETED, MODEL_FAILED, INVALID_RESPONSE, MODEL_LIMIT, TOOL_LIMIT, TOOL_FAILED, BUDGET_REJECTED, COUNT_UNAVAILABLE, DAILY_LIMIT, CREDIT_EXHAUSTED }
    public enum ToolStatus { SUCCEEDED, FAILED, CACHED }
    public enum MessageSource { LLM, SERVER_RECEIPT, SERVER_FALLBACK }

    /** 확인된 곳이 없을 때 함께 보내는, 확인하지 못한 장소. 앱은 사용자가 보겠다고 할 때만 line과 함께 보여 준다. */
    public record Unconfirmed(
            List<JsonNode> items,
            List<PlaceNote> placeNotes,
            DialogueCut line
    ) {}

    /** "조건이 딱 확인되지는 않은 곳". 확인된 곳과 섞지 않고 line과 함께 따로 보여 준다. */
    public record PartlyConfirmed(
            List<JsonNode> items,
            List<PlaceNote> placeNotes,
            DialogueCut line
    ) {}

    /**
     * 다닐 수 있는 곳을 찾아 줄 수 없을 때 앱이 보여 줄 누리집.
     *
     * @param canIgnoreBodyCondition 앱이 "몸 상태는 빼고 찾아보기"를 함께 보일 것인가
     */
    public record AccessGuide(
            String label,
            String url,
            boolean canIgnoreBodyCondition
    ) {}

    public record Citation(Long placeId, String evidenceId, String sourceId, String quote) {}

    public record ToolObservation(
            String callId,
            String name,
            String arguments,
            ToolStatus status,
            ResultType type,
            JsonNode publicData,
            String resultId
    ) {}
}
