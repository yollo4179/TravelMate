package com.yollo.TravelMate.ai.llm.derived;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import com.fasterxml.jackson.databind.JsonNode;
import com.yollo.TravelMate.ai.llm.base.*;
import com.yollo.TravelMate.ai.llm.budget.*;
import com.yollo.TravelMate.ai.llm.observation.ExecutionRecorder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.service.ConversationAnswerContract;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class OpenAiLlmClient implements LlmStrategy {
    private static final ObjectMapper JSON = new ObjectMapper();
    /** 스트리밍 호출의 출력 토큰 상한. 화면에 바로 보이는 대화 답변은 짧게 유지해 비용과 대기 시간을 줄인다. */
    private static final int MAX_STREAM_OUTPUT_TOKENS = 512;
    private final RestClient restClient;
    private final String apiKey;
    private final int maxOutputTokens;
    private final TokenBudget.Limits limits;
    private final LlmCallGuard guard;
    private final OpenAiToolContracts.Mode toolContractMode;
    private final OpenAiBatchBudget batchBudget;
    private final ConversationResponseFormat responseFormat;
    private BatchBudgetRequirement budgetRequirement;
    private ReasoningMode reasoningMode = ReasoningMode.DISABLED;
    // Per response kind (structured output name): reading LiLi's first turn gains from brief reasoning, while the
    // longer recommendation and plan calls, which users already wait for, stay without it.
    private Map<String, ReasoningMode> reasoningByOutput = Map.of();
    // 같은 입력의 판정이 되도록 덜 흔들리게 한다. 추론을 켠 호출은 공급자가 temperature를 거절하므로 함께 쓰지 않는다.
    private Map<String, Double> temperatureByOutput = Map.of();
    // 응답 종류마다 다른 모델. 없으면 기본 모델이다.
    private Map<String, String> modelByOutput = Map.of();
    private InputCountPolicy inputCountPolicy = InputCountPolicy.PROVIDER_ALWAYS;
    /** 대화 호출(chat)을 스트리밍으로 보낼지. true면 도구 호출과 답변을 만들어지는 대로 받는다(openai.streaming-enabled). */
    private boolean streamingEnabled;

    @Autowired
    public OpenAiLlmClient(
            @Value("${openai.base-url:https://api.openai.com/v1}") String baseUrl,
            @Value("${openai.model:}") String model,
            @Value("${openai.api-key:}") String apiKey,
            @Value("${openai.max-output-tokens:1536}") int maxOutputTokens,
            @Value("${openai.context-tokens:0}") long contextTokens,
            @Value("${openai.model-output-limit:0}") long modelOutputLimit,
            @Value("${openai.limits-model:}") String limitsModel,
            @Value("${openai.limits-source:}") String limitsSource,
            @Value("${openai.tool-contract-mode:CANONICAL}") OpenAiToolContracts.Mode toolContractMode,
            @Value("${openai.conversation-response-format:PROMPT_ONLY}") ConversationResponseFormat responseFormat,
            @Value("${openai.reasoning-mode:DISABLED}") ReasoningMode reasoningMode,
            @Value("${openai.model-by-output:}") String modelByOutput,
            @Value("${openai.reasoning-by-output:}") String reasoningByOutput,
            @Value("${openai.temperature-by-output:}") String temperatureByOutput,
            @Value("${openai.evaluation-budget-requirement:OPTIONAL}") BatchBudgetRequirement budgetRequirement,
            @Value("${openai.input-count-policy:PROVIDER_ALWAYS}") InputCountPolicy inputCountPolicy,
            @Value("${openai.streaming-enabled:true}") boolean streamingEnabled,
            OpenAiBatchBudget batchBudget,
            LlmCallGuard guard
    ) {
        this(LlmHttpClients.create(baseUrl), apiKey, TokenBudget.Limits.builder()
                .provider(LlmProvider.OPENAI).model(model).contextTokens(contextTokens).outputReservation(maxOutputTokens)
                .modelOutputLimit(modelOutputLimit).limitsModel(limitsModel).limitsSource(limitsSource).build(), guard, toolContractMode, batchBudget, responseFormat);
        this.reasoningMode = java.util.Objects.requireNonNull(reasoningMode);
        this.modelByOutput = byOutput(modelByOutput, java.util.function.Function.identity());
        this.reasoningByOutput = byOutput(reasoningByOutput, ReasoningMode::valueOf);
        this.temperatureByOutput = byOutput(temperatureByOutput, Double::valueOf);
        this.budgetRequirement = java.util.Objects.requireNonNull(budgetRequirement);
        this.inputCountPolicy = java.util.Objects.requireNonNull(inputCountPolicy);
        this.streamingEnabled = streamingEnabled;
    }

    /** 스트리밍 사용 여부를 정한다. 테스트와 코드에서 만든 클라이언트용. */
    public OpenAiLlmClient streaming(boolean enabled) {
        this.streamingEnabled = enabled;
        return this;
    }

    /** Selects how inputs are bounded before dispatch; the default keeps the provider count on every call. */
    /** Overrides the reasoning mode for the named structured outputs, e.g. {"lili_router_v1": LOW}. */
    public OpenAiLlmClient reasoningByOutput(Map<String, ReasoningMode> modes) {
        this.reasoningByOutput = Map.copyOf(modes);
        return this;
    }

    public OpenAiLlmClient modelByOutput(Map<String, String> models) {
        this.modelByOutput = Map.copyOf(models);
        return this;
    }

    public OpenAiLlmClient temperatureByOutput(Map<String, Double> temperatures) {
        this.temperatureByOutput = Map.copyOf(temperatures);
        return this;
    }

    /** "lili_router_v1=LOW,recommendation_answer_v1=DISABLED"; blank means no override. */
    static <T> Map<String, T> byOutput(
            String setting,
            java.util.function.Function<String, T> parse
    ) {
        if (setting == null || setting.isBlank()) return Map.of();
        return java.util.Arrays.stream(setting.split(","))
                .map(String::strip)
                .filter(entry -> !entry.isEmpty())
                .map(entry -> entry.split("=", 2))
                .collect(java.util.stream.Collectors.toUnmodifiableMap(
                        pair -> pair[0].strip(),
                        pair -> parse.apply(pair[1].strip())));
    }

    public OpenAiLlmClient inputCountPolicy(InputCountPolicy policy) {
        this.inputCountPolicy = java.util.Objects.requireNonNull(policy);
        return this;
    }

    public OpenAiLlmClient(
            RestClient restClient,
            String model,
            String apiKey,
            int maxOutputTokens
    ) {
        this(restClient, apiKey, TokenBudget.Limits.builder().provider(LlmProvider.OPENAI).model(model)
                .outputReservation(maxOutputTokens).build(),
                new LlmCallGuard(JSON, new ExecutionRecorder("build/observations")));
    }

    public OpenAiLlmClient(
            RestClient restClient,
            String apiKey,
            TokenBudget.Limits limits,
            LlmCallGuard guard
    ) {
        this(restClient, apiKey, limits, guard, OpenAiToolContracts.Mode.CANONICAL);
    }

    public OpenAiLlmClient(
            RestClient restClient,
            String apiKey,
            TokenBudget.Limits limits,
            LlmCallGuard guard,
            OpenAiToolContracts.Mode toolContractMode
    ) {
        this(restClient, apiKey, limits, guard, toolContractMode, new OpenAiBatchBudget(""));
    }

    public OpenAiLlmClient(
            RestClient restClient,
            String apiKey,
            TokenBudget.Limits limits,
            LlmCallGuard guard,
            OpenAiToolContracts.Mode toolContractMode,
            OpenAiBatchBudget batchBudget
    ) {
        this(restClient, apiKey, limits, guard, toolContractMode, batchBudget, ConversationResponseFormat.PROMPT_ONLY);
    }

    public OpenAiLlmClient(
            RestClient restClient,
            String apiKey,
            TokenBudget.Limits limits,
            LlmCallGuard guard,
            OpenAiToolContracts.Mode toolContractMode,
            OpenAiBatchBudget batchBudget,
            ConversationResponseFormat responseFormat
    ) {
        this.restClient = restClient;
        this.apiKey = apiKey;
        this.maxOutputTokens = Math.toIntExact(limits.outputReservation());
        this.limits = limits;
        this.guard = guard;
        this.toolContractMode = toolContractMode;
        this.batchBudget = batchBudget;
        this.budgetRequirement = toolContractMode == OpenAiToolContracts.Mode.STRICT_SEARCH_V1
                ? BatchBudgetRequirement.REQUIRED : BatchBudgetRequirement.OPTIONAL;
        this.responseFormat = java.util.Objects.requireNonNull(responseFormat);
    }

    @Override
    public boolean supports(LlmProvider provider) {
        return provider == LlmProvider.OPENAI;
    }

    @Override
    public String generate(String systemPrompt, String userPrompt) {
        var response = complete(List.of(
                LlmMessage.text(LlmMessage.Role.SYSTEM, systemPrompt),
                LlmMessage.text(LlmMessage.Role.USER, userPrompt)
        ), List.of(), true);
        if (!response.toolCalls().isEmpty()) throw new IllegalStateException("계획 JSON 대신 도구 호출을 반환했습니다.");
        return response.content();
    }

    @Override
    public LlmTurn chat(List<LlmMessage> messages, List<LlmTurn.ToolDefinition> tools) {
        return complete(messages, tools, false, null, streamDelta());
    }

    @Override
    public LlmTurn chat(List<LlmMessage> messages, List<LlmTurn.ToolDefinition> tools, StructuredOutput output) {
        return complete(messages, tools, false, output, streamDelta());
    }

    /** 답변 글자 조각을 onTextDelta로 넘기며 대화 호출을 한다. 구조화 출력(StructuredOutput)은 받지 않는 대화 답변 경로다. */
    @Override
    public LlmTurn chatStream(
            List<LlmMessage> messages,
            List<LlmTurn.ToolDefinition> tools,
            Consumer<String> onTextDelta
    ) {
        return complete(messages, tools, false, null, java.util.Objects.requireNonNull(onTextDelta));
    }

    /** 스키마를 강제한 호출(LiLi 대사 등)을 스트리밍한다. 조각은 스키마 JSON 원문이다. */
    @Override
    public LlmTurn chatStream(
            List<LlmMessage> messages,
            List<LlmTurn.ToolDefinition> tools,
            StructuredOutput output,
            Consumer<String> onTextDelta
    ) {
        return complete(messages, tools, false, output, java.util.Objects.requireNonNull(onTextDelta));
    }

    /** 조각을 화면에 보이지 않는 호출도 스트리밍 설정이면 같은 경로로 보낸다(조각은 버림). null이면 한 번에 받는다. */
    private Consumer<String> streamDelta() {
        return streamingEnabled ? ignored -> {} : null;
    }

    private LlmTurn complete(
            List<LlmMessage> messages,
            List<LlmTurn.ToolDefinition> tools,
            boolean jsonOutput
    ) {
        return complete(messages, tools, jsonOutput, null, null);
    }

    private LlmTurn complete(
            List<LlmMessage> messages,
            List<LlmTurn.ToolDefinition> tools,
            boolean jsonOutput,
            StructuredOutput output,
            Consumer<String> onTextDelta
    ) {
        var preparedTools = OpenAiToolContracts.prepare(tools, toolContractMode);
        TokenBudget.Limits limits = limits(output);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", limits.model());
        request.put("prompt_cache_key", promptCacheKey(output, jsonOutput, tools));
        request.put("input", messages.stream().flatMap(message -> wireItems(message).stream()).toList());
        request.put("stream", onTextDelta != null);
        request.put("store", false);
        request.put("service_tier", "default");
        request.put("truncation", "disabled");
        // 짧은 상한은 대화 답변 스트리밍에만 둔다. 스키마 호출은 추론 토큰도 출력 상한에 포함되므로 원래 상한을 쓴다.
        request.put("max_output_tokens", onTextDelta == null || output != null
                ? maxOutputTokens : Math.min(maxOutputTokens, MAX_STREAM_OUTPUT_TOKENS));
        var mode = output == null ? reasoningMode : reasoningByOutput.getOrDefault(output.name(), reasoningMode);
        mode.effort().ifPresent(effort -> request.put("reasoning", Map.of("effort", effort)));
        if (output != null && temperatureByOutput.containsKey(output.name())) request.put("temperature", temperatureByOutput.get(output.name()));
        if (jsonOutput) request.put("text", Map.of("format", responseFormat == ConversationResponseFormat.JSON_SCHEMA_V1
                ? Map.of("type", "json_schema", "name", "draft_plan_v1", "strict", true,
                    "schema", com.yollo.TravelMate.domain.plan.prompts.GeneratedPlanOutputContract.schema())
                : Map.of("type", "json_object")));
        if (output != null) {
            // An explicit caller schema wins: the LiLi turn needs Strict JSON even when it is offered no tools.
            request.put("text", Map.of("format", Map.of(
                    "type", "json_schema",
                    "name", output.name(),
                    "strict", true,
                    "schema", output.schema()
            )));
        } else if (!jsonOutput && !tools.isEmpty() && responseFormat == ConversationResponseFormat.JSON_SCHEMA_V1) {
            request.put("text", Map.of("format", Map.of(
                    "type", "json_schema",
                    "name", "conversation_answer_v1",
                    "strict", true,
                    "schema", ConversationAnswerContract.schema()
            )));
        }
        if (!tools.isEmpty()) {
            request.put("tools", preparedTools.stream().map(tool -> Map.of(
                    "type", "function",
                    "name", tool.definition().name(),
                    "description", tool.definition().description(),
                    "parameters", tool.parameters(),
                    "strict", tool.strict()
            )).toList());
            request.put("parallel_tool_calls", false);
        }
        JsonNode wireRequest = JSON.valueToTree(request);
        var reservation = new java.util.concurrent.atomic.AtomicReference<OpenAiBatchBudget.Reservation>();
        var countedInput = new java.util.concurrent.atomic.AtomicReference<TokenBudget.Count>();
        try {
            return guard.call(limits, wireRequest, () -> {
                    if (budgetRequirement == BatchBudgetRequirement.REQUIRED) batchBudget.requireConfigured();
                    reservation.set(batchBudget.reserve(limits));
                    var counted = countInput(wireRequest, limits);
                    countedInput.set(counted);
                    return counted;
                },
                () -> infer(request, onTextDelta), this::receipt, response -> {
                    batchBudget.verifyProvider(reservation.get(), response);
                    batchBudget.observe(reservation.get(), receipt(response), countedInput.get());
                    return decode(response, preparedTools);
                });
        } catch (RuntimeException exception) {
            batchBudget.halt(reservation.get());
            throw exception;
        }
    }

    /**
     * Requests of one kind share the same system prompt and output schema, so one stable key per kind keeps them on
     * the same cache route. Before GPT-5.6 OpenAI routes cache lookups by this key; it never guarantees a hit.
     * Measured before the key: router calls had 52% of input cached, recommendation and plan calls under 4%.
     */
    public static String promptCacheKey(StructuredOutput output, boolean jsonOutput, List<LlmTurn.ToolDefinition> tools) {
        if (output != null) return "travelmate-" + output.name();
        if (jsonOutput) return "travelmate-draft_plan_v1";
        return tools.isEmpty() ? "travelmate-text" : "travelmate-conversation_answer_v1";
    }

    /** shortcut: 따로 정한 모델도 기본 모델의 한도를 넘지 않게 부른다. 한도가 더 작은 모델을 쓰려면 모델마다 한도를 받아야 한다. */
    private TokenBudget.Limits limits(StructuredOutput output) {
        String chosen = output == null ? null : modelByOutput.get(output.name());
        return chosen == null ? limits : limits.toBuilder().model(chosen).limitsModel(chosen).build();
    }

    private TokenBudget.Count countInput(
            JsonNode wireRequest,
            TokenBudget.Limits limits
    ) {
        var countRequest = JSON.createObjectNode();
        for (String name : List.of("model", "input", "tools", "text", "parallel_tool_calls")) {
            if (wireRequest.has(name)) countRequest.set(name, wireRequest.get(name));
        }
        return InputCountMethod.count(inputCountPolicy, countRequest, limits, () -> providerCount(countRequest));
    }

    private TokenBudget.Count providerCount(JsonNode countRequest) {
        if (apiKey.isBlank()) throw new IllegalStateException("OpenAI API 키 설정이 필요합니다.");
        final JsonNode count;
        try {
            count = restClient.post().uri("/responses/input_tokens")
                    .header("Authorization", "Bearer " + apiKey).body(countRequest).retrieve().body(JsonNode.class);
        } catch (org.springframework.web.client.RestClientResponseException exception) {
            throw rejected(exception) instanceof ProviderCreditException credit ? credit : exception;
        }
        Long tokens = count == null ? null : TokenBudget.reported(count, "input_tokens");
        if (tokens == null || !"response.input_tokens".equals(count.path("object").asText())) {
            throw new IllegalStateException("OpenAI 입력 토큰 확인값이 없습니다.");
        }
        return new TokenBudget.Count(tokens, TokenBudget.Quality.CONFIRMED_API,
                "OPENAI_RESPONSES_INPUT_TOKENS", null, count);
    }

    private JsonNode infer(Map<String, Object> request, Consumer<String> onTextDelta) {
        try {
            if (onTextDelta != null) {
                return restClient.post().uri("/responses")
                        .header("Authorization", "Bearer " + apiKey)
                        .body(request).exchange((httpRequest, response) -> {
                            if (!response.getStatusCode().is2xxSuccessful()) {
                                // 스트림 경로도 일반 호출과 같이 상태·오류 type·code를 남기도록, 공급자 오류 응답으로 던진다.
                                // 그러지 않으면 키 오류(401)·요청 오류(400)가 모두 연결 실패처럼 기록된다.
                                throw new org.springframework.web.client.RestClientResponseException(
                                        "OpenAI streaming request failed",
                                        response.getStatusCode(),
                                        response.getStatusText(),
                                        response.getHeaders(),
                                        response.getBody().readAllBytes(),
                                        StandardCharsets.UTF_8);
                            }
                            return OpenAiResponseStream.read(response.getBody(), onTextDelta);
                        });
            }
            return restClient.post().uri("/responses")
                    .header("Authorization", "Bearer " + apiKey)
                    .body(request).retrieve().body(JsonNode.class);
        } catch (org.springframework.web.client.RestClientResponseException exception) {
            // 공급자 오류 본문이나 인증 헤더를 외부 응답·작업 실패 사유에 노출하지 않는다.
            // 상태 코드와 오류 type·code만 남긴다. message는 입력 일부를 담을 수 있어 제외한다.
            throw rejected(exception);
        } catch (ProviderCreditException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new IllegalStateException("OpenAI 서버 호출에 실패했습니다. " + exception.getClass().getSimpleName());
        }
    }

    private static ProviderRejectedException rejected(org.springframework.web.client.RestClientResponseException exception) {
        String type = providerErrorField(exception, "type");
        String code = providerErrorField(exception, "code");
        String message = "OpenAI 서버 호출에 실패했습니다. status=" + exception.getStatusCode().value() + " type=" + type + " code=" + code;
        return ProviderCreditException.matches(type, code) ? new ProviderCreditException(message) : new ProviderRejectedException(message);
    }

    private static String providerErrorField(org.springframework.web.client.RestClientResponseException exception, String field) {
        try {
            return JSON.readTree(exception.getResponseBodyAsString()).path("error").path(field).asText("unknown");
        } catch (Exception unreadable) {
            return "unreadable";
        }
    }

    private TokenBudget.Receipt receipt(JsonNode response) {
        var usage = response.path("usage");
        var calls = JSON.createArrayNode();
        response.path("output").forEach(item -> {
            if ("function_call".equals(item.path("type").asText())) calls.add(item.deepCopy());
        });
        return new TokenBudget.Receipt(new TokenBudget.Usage(
                TokenBudget.reported(usage, "input_tokens"), TokenBudget.reported(usage, "output_tokens"),
                TokenBudget.reported(usage.path("output_tokens_details"), "reasoning_tokens"),
                TokenBudget.reported(usage.path("input_tokens_details"), "cached_tokens")
        ), calls, response.path("status").asText(null));
    }

    private LlmTurn decode(JsonNode response, List<OpenAiToolContracts.PreparedTool> tools) {
        if (response == null || !"completed".equals(response.path("status").asText())
                || !response.path("output").isArray()) {
            throw new IllegalStateException("OpenAI 응답이 비어 있거나 완료되지 않았습니다.");
        }
        StringBuilder content = new StringBuilder();
        List<LlmTurn.ToolCall> calls = new ArrayList<>();
        List<JsonNode> continuation = new ArrayList<>();
        response.get("output").forEach(item -> {
            continuation.add(item.deepCopy());
            if ("function_call".equals(item.path("type").asText())) {
                var nativeCall = new LlmTurn.ToolCall(
                        item.path("call_id").asText(),
                        item.path("name").asText(),
                        item.path("arguments").asText()
                );
                calls.add(tools.stream().filter(tool -> tool.definition().name().equals(nativeCall.name())).findFirst()
                        .map(tool -> tool.adapt(nativeCall)).orElse(nativeCall));
            }
            if ("message".equals(item.path("type").asText())) {
                item.path("content").forEach(part -> {
                    if ("refusal".equals(part.path("type").asText())) {
                        throw new IllegalStateException("OpenAI 모델이 응답을 거부했습니다.");
                    }
                    if ("output_text".equals(part.path("type").asText())) content.append(part.path("text").asText());
                });
            }
        });
        return LlmTurn.builder().content(content.toString()).toolCalls(calls).continuation(continuation).build();
    }

    private List<Object> wireItems(LlmMessage message) {
        if (message.role() == LlmMessage.Role.TOOL) {
            return List.of(Map.of("type", "function_call_output", "call_id", message.toolCallId(), "output", message.content()));
        }
        if (!message.continuation().isEmpty()) return new ArrayList<>(message.continuation());
        return List.of(Map.of("role", message.role().name().toLowerCase(Locale.ROOT), "content", message.content()));
    }
}
