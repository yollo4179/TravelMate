package com.yollo.TravelMate.domain.conversation.service;

import java.util.ArrayList;
import java.util.List;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.ai.llm.budget.ProviderCreditException;
import com.yollo.TravelMate.ai.llm.budget.TokenBudgetException;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.CharacterEmotion;
import com.yollo.TravelMate.domain.conversation.data.ConversationIntent;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Termination;
import com.yollo.TravelMate.domain.conversation.data.DialogueCut;
import com.yollo.TravelMate.domain.conversation.data.LiliBranch;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.conversation.pipeline.ModelModule;
import com.yollo.TravelMate.domain.conversation.tool.ToolSchemas;
import com.yollo.TravelMate.domain.place.data.internal.Sido;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Calls LiLi with a versioned prompt and Strict schema, then validates the reply on the server again. */
@Component
@RequiredArgsConstructor
public class LiliTurns {
    private final ConversationGenerationPipeline generation;
    private final ObjectMapper mapper;

    // PLAN_FAILURE is LiLi's reaction to a failed draft job, made inside the job rather than in a conversation turn.
    public enum Stage { ROUTER, FOLLOW_UP, BODY_CONDITION, JUDGMENT, DECISION, DECISION_CONDITIONS, DECISION_GRADES, SUPPORT_CHECK, CONDITION_ROLES, CONDITION_LEVELS, OPPOSING_EVIDENCE, RECOMMENDATION, PLAN_FAILURE }

    public record Decision(
            LiliBranch branch,
            ConversationIntent intent,
            String searchQuery,
            Sido requestedRegion,
            String requestedCity,
            List<Integer> excludePositions,
            CharacterEmotion emotion,
            String message,
            List<String> choices
    ) {
        public DialogueCut cut() {
            return new DialogueCut(message, emotion);
        }
    }

    public record Reply(
            ConversationIntent intent,
            CharacterEmotion emotion,
            String message,
            List<String> choices
    ) {
        public DialogueCut cut() {
            return new DialogueCut(message, emotion);
        }

        public Reply withoutChoices() {
            return new Reply(intent, emotion, message, List.of());
        }
    }

    /** 답이 왔지만 약속한 형식이 아니다. 호출 자체가 실패한 경우와 구분한다. */
    public static class InvalidAnswerException extends RuntimeException {
        InvalidAnswerException(Exception cause) {
            super(cause);
        }
    }

    static Termination termination(Exception exception) {
        if (exception instanceof InvalidAnswerException) return Termination.INVALID_RESPONSE;
        if (exception instanceof ProviderCreditException) return Termination.CREDIT_EXHAUSTED;
        if (!(exception instanceof TokenBudgetException budget)) return Termination.MODEL_FAILED;
        return switch (budget.reason()) {
            case COUNT_UNAVAILABLE -> Termination.COUNT_UNAVAILABLE;
            case DAILY_COST_LIMIT -> Termination.DAILY_LIMIT;
            default -> Termination.BUDGET_REJECTED;
        };
    }

    /** 한 번 부르고, 성공과 실패를 모두 기록하고, 형식을 확인한 답을 돌려준다. */
    public JsonNode answer(
            Stage stage,
            LiliPrompts.Prompt prompt,
            ConversationRequest request,
            JsonNode userInput,
            String outputName,
            JsonNode outputSchema
    ) {
        long started = System.nanoTime();
        LlmTurn completion = null;
        try {
            completion = call(prompt, request, userInput, outputName, outputSchema);
        } finally {
            record(stage, prompt, completion, (System.nanoTime() - started) / 1_000_000.0);
        }
        try {
            return strict(completion.content(), outputSchema);
        } catch (Exception exception) {
            throw new InvalidAnswerException(exception);
        }
    }

    public LlmTurn call(
            LiliPrompts.Prompt prompt,
            ConversationRequest request,
            JsonNode userInput,
            String outputName,
            JsonNode outputSchema
    ) {
        return call(prompt, request, userInput, outputName, outputSchema, null);
    }

    /** LiLi 호출을 하되, onTextDelta가 있으면 응답 JSON 조각을 만들어지는 대로 넘긴다(null이면 한 번에 받음). */
    public LlmTurn call(
            LiliPrompts.Prompt prompt,
            ConversationRequest request,
            JsonNode userInput,
            String outputName,
            JsonNode outputSchema,
            java.util.function.Consumer<String> onTextDelta
    ) {
        List<LlmMessage> messages = new ArrayList<>();
        messages.add(LlmMessage.text(LlmMessage.Role.SYSTEM, LiliPrompts.text(prompt)));
        request.history().forEach(message -> messages.add(LlmMessage.text(
                LlmMessage.Role.valueOf(message.role().name()), message.content())));
        messages.add(LlmMessage.text(LlmMessage.Role.USER, userInput.toString()));
        return generation.execute(new ModelModule.Input(
                messages,
                List.of(),
                new StructuredOutput(outputName, outputSchema),
                onTextDelta));
    }

    /** ROUTE for LiLi's first decision, MODEL_TURN for later calls, so evaluators can tell them apart. */
    public void record(Stage stage, LiliPrompts.Prompt prompt, LlmTurn completion, double durationMs) {
        var event = mapper.createObjectNode().put("stage", stage.name()).put("prompt", prompt.name())
                .put("promptSha256", LiliPrompts.sha256(prompt)).put("durationMs", durationMs)
                .put("content", completion == null ? null : completion.content());
        if (stage == Stage.ROUTER) {
            ObservationContext.record(ObservationContext.Event.ROUTE, event);
            return;
        }
        event.set("toolCalls", mapper.createArrayNode());
        ObservationContext.record(ObservationContext.Event.MODEL_TURN, event);
    }

    public Decision decision(String content) throws Exception {
        JsonNode node = strict(content, LiliTurnContract.routerSchema());
        var branch = LiliBranch.valueOf(node.get("branch").asText());
        String query = node.get("search_query").isNull() ? null : node.get("search_query").asText().strip();
        if (branch.requiresSearchQuery() && (query == null || query.isBlank())) {
            throw new IllegalArgumentException("A search or plan branch needs a search query");
        }
        return new Decision(
                branch,
                ConversationIntent.valueOf(node.get("intent").asText()),
                branch.requiresSearchQuery() ? query : null,
                node.get("requested_region").isNull() ? null : Sido.fromLabel(node.get("requested_region").asText()).orElse(null),
                node.get("requested_city").isNull() || node.get("requested_city").asText().isBlank() ? null
                        : node.get("requested_city").asText().strip(),
                // Positions only mean something for a search over the list the user is looking at.
                branch == LiliBranch.SEARCH_PLACES ? positions(node.get("exclude_positions")) : List.of(),
                CharacterEmotion.valueOf(node.get("emotion").asText()),
                node.get("message").asText().strip(),
                branch == LiliBranch.CLARIFY ? texts(node.get("choices")) : List.of()
        );
    }

    public Reply reply(String content) throws Exception {
        JsonNode node = strict(content, LiliTurnContract.replySchema());
        return new Reply(
                ConversationIntent.valueOf(node.get("intent").asText()),
                CharacterEmotion.valueOf(node.get("emotion").asText()),
                node.get("message").asText().strip(),
                texts(node.get("choices"))
        );
    }

    private JsonNode strict(String content, JsonNode schema) throws Exception {
        JsonNode node = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(content);
        if (node == null) throw new IllegalArgumentException("LiLi returned no JSON");
        ToolSchemas.validate(schema, node);
        return node;
    }

    private static List<Integer> positions(JsonNode array) {
        List<Integer> values = new ArrayList<>();
        array.forEach(value -> values.add(value.intValue()));
        return List.copyOf(values);
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asText().strip()));
        return List.copyOf(values);
    }
}
