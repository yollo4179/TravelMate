package com.yollo.TravelMate;

import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.*;
import com.yollo.TravelMate.ai.llm.budget.*;
import com.yollo.TravelMate.ai.llm.derived.*;
import com.yollo.TravelMate.ai.llm.observation.ExecutionRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OpenAiStreamingTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private String frame(String type, String payloadField, Object payload) throws Exception {
        var event = mapper.createObjectNode().put("type", type);
        event.set(payloadField, mapper.valueToTree(payload));
        return "data: " + event + "\n\n";
    }

    private JsonNode completed() throws Exception {
        return mapper.readTree("""
                {"status":"completed","model":"gpt-mock","service_tier":"default",
                 "usage":{"input_tokens":60,"output_tokens":9,"output_tokens_details":{"reasoning_tokens":0}},
                 "output":[{"type":"message","content":[{"type":"output_text","text":"hello"}]}]}
                """);
    }

    @Test
    void forwardsAChunkWhileProviderIsStillGeneratingAndRequiresItsCompletedReceipt() throws Exception {
        try (var input = new PipedInputStream(); var output = new PipedOutputStream(input)) {
            var firstChunk = new CompletableFuture<String>();
            var completion = CompletableFuture.supplyAsync(() -> {
                try { return OpenAiResponseStream.read(input, firstChunk::complete); }
                catch (IOException exception) { throw new java.io.UncheckedIOException(exception); }
            });
            output.write(frame("response.output_text.delta", "delta", "hello").getBytes(StandardCharsets.UTF_8));
            output.flush();
            assertEquals("hello", firstChunk.get(5, TimeUnit.SECONDS));
            assertFalse(completion.isDone(), "A real delta must reach the caller before provider completion");
            output.write(frame("response.completed", "response", completed()).getBytes(StandardCharsets.UTF_8));
            output.flush();
            assertEquals(60, completion.get(5, TimeUnit.SECONDS).path("usage").path("input_tokens").asInt());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void streamStillCountsInputOnceReservesBudgetAndObservesActualUsage(boolean downstreamStreaming) throws Exception {
        var builder = RestClient.builder().baseUrl("https://mock.invalid/v1");
        var server = MockRestServiceServer.bindTo(builder).build();
        var budget = mock(OpenAiBatchBudget.class);
        var limits = TokenBudget.Limits.builder().provider(LlmProvider.OPENAI).model("gpt-mock")
                .contextTokens(100).outputReservation(20).modelOutputLimit(100)
                .limitsModel("gpt-mock").limitsSource("MOCK").build();
        var client = new OpenAiLlmClient(builder.build(), "mock-key", limits,
                new LlmCallGuard(mapper, mock(ExecutionRecorder.class)), OpenAiToolContracts.Mode.CANONICAL,
                budget).streaming(true);
        server.expect(requestTo("https://mock.invalid/v1/responses/input_tokens"))
                .andRespond(withSuccess("{\"object\":\"response.input_tokens\",\"input_tokens\":60}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.invalid/v1/responses"))
                .andExpect(jsonPath("$.stream").value(true))
                .andExpect(jsonPath("$.reasoning.effort").value("none"))
                .andExpect(jsonPath("$.max_output_tokens").value(20))
                .andRespond(withSuccess(frame("response.output_text.delta", "delta", "hello")
                        + frame("response.completed", "response", completed()), MediaType.TEXT_EVENT_STREAM));
        List<String> chunks = new ArrayList<>();
        var messages = List.of(LlmMessage.text(LlmMessage.Role.USER, "question"));
        var result = downstreamStreaming ? client.chatStream(messages, List.of(), chunks::add) : client.chat(messages, List.of());
        assertEquals(downstreamStreaming ? List.of("hello") : List.of(), chunks);
        assertEquals("hello", result.content());
        verify(budget).reserve(limits);
        verify(budget).observe(isNull(), argThat(receipt -> receipt.usage().inputTokens() == 60), any());
        server.verify();
    }

    @Test
    void conversationOutputIsBoundedWithoutWeakeningTheExistingLargerBudgetReservation() throws Exception {
        var builder = RestClient.builder().baseUrl("https://mock.invalid/v1");
        var server = MockRestServiceServer.bindTo(builder).build();
        var limits = TokenBudget.Limits.builder().provider(LlmProvider.OPENAI).model("gpt-mock")
                .contextTokens(8192).outputReservation(1536).modelOutputLimit(128000)
                .limitsModel("gpt-mock").limitsSource("MOCK").build();
        var budget = mock(OpenAiBatchBudget.class);
        var client = new OpenAiLlmClient(builder.build(), "mock-key", limits,
                new LlmCallGuard(mapper, mock(ExecutionRecorder.class)), OpenAiToolContracts.Mode.CANONICAL,
                budget).streaming(true);
        server.expect(requestTo("https://mock.invalid/v1/responses/input_tokens"))
                .andRespond(withSuccess("{\"object\":\"response.input_tokens\",\"input_tokens\":60}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.invalid/v1/responses"))
                .andExpect(jsonPath("$.stream").value(true))
                .andExpect(jsonPath("$.max_output_tokens").value(512))
                .andRespond(withSuccess(frame("response.completed", "response", completed()), MediaType.TEXT_EVENT_STREAM));
        client.chat(List.of(LlmMessage.text(LlmMessage.Role.USER, "question")), List.of());
        verify(budget).reserve(argThat(reservation -> reservation.outputReservation() == 1536));
        server.verify();
    }

    @Test
    void streamedProviderErrorKeepsTheStatusAndErrorCodeInsteadOfLookingLikeAConnectionFailure() {
        var builder = RestClient.builder().baseUrl("https://mock.invalid/v1");
        var server = MockRestServiceServer.bindTo(builder).build();
        var limits = TokenBudget.Limits.builder().provider(LlmProvider.OPENAI).model("gpt-mock")
                .contextTokens(8192).outputReservation(1536).modelOutputLimit(128000)
                .limitsModel("gpt-mock").limitsSource("MOCK").build();
        var client = new OpenAiLlmClient(builder.build(), "mock-key", limits,
                new LlmCallGuard(mapper, mock(ExecutionRecorder.class)), OpenAiToolContracts.Mode.CANONICAL,
                mock(OpenAiBatchBudget.class)).streaming(true);
        server.expect(requestTo("https://mock.invalid/v1/responses/input_tokens"))
                .andRespond(withSuccess("{\"object\":\"response.input_tokens\",\"input_tokens\":60}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.invalid/v1/responses"))
                .andRespond(withUnauthorizedRequest().contentType(MediaType.APPLICATION_JSON).body(
                        "{\"error\":{\"message\":\"Incorrect API key\",\"type\":\"invalid_request_error\",\"code\":\"invalid_api_key\"}}"));
        var failure = assertThrows(RuntimeException.class,
                () -> client.chat(List.of(LlmMessage.text(LlmMessage.Role.USER, "question")), List.of()));
        assertTrue(failure.getMessage().contains("status=401"), failure.getMessage());
        assertTrue(failure.getMessage().contains("code=invalid_api_key"), failure.getMessage());
        assertFalse(failure.getMessage().contains("Incorrect API key"), "provider message can echo input, so it stays out");
    }

    @ParameterizedTest
    @ValueSource(strings = {"관광지", "궁"})
    void streamedToolCallsStillEnforceTheSameStrictCategoryContract(String category) throws Exception {
        var builder = RestClient.builder().baseUrl("https://mock.invalid/v1");
        var server = MockRestServiceServer.bindTo(builder).build();
        var limits = TokenBudget.Limits.builder().provider(LlmProvider.OPENAI).model("gpt-mock")
                .contextTokens(8192).outputReservation(1536).modelOutputLimit(128000)
                .limitsModel("gpt-mock").limitsSource("MOCK").build();
        var budget = mock(OpenAiBatchBudget.class);
        var client = new OpenAiLlmClient(builder.build(), "mock-key", limits,
                new LlmCallGuard(mapper, mock(ExecutionRecorder.class)), OpenAiToolContracts.Mode.STRICT_SEARCH_V1,
                budget).streaming(true);
        var arguments = mapper.createObjectNode().put("query", "왕실 가족의 거처").put("category", category).put("limit", 5);
        arguments.putNull("region").putNull("city").putNull("area").putNull("exclude_place_ids");
        var response = (com.fasterxml.jackson.databind.node.ObjectNode) completed();
        response.putArray("output").addObject().put("type", "function_call").put("name", "search_places")
                .put("call_id", "call-1").put("arguments", arguments.toString());
        server.expect(requestTo("https://mock.invalid/v1/responses/input_tokens"))
                .andExpect(jsonPath("$.tools[0].strict").value(true))
                .andRespond(withSuccess("{\"object\":\"response.input_tokens\",\"input_tokens\":60}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.invalid/v1/responses"))
                .andExpect(jsonPath("$.tools[0].strict").value(true))
                .andExpect(jsonPath("$.stream").value(true))
                .andRespond(withSuccess(frame("response.completed", "response", response), MediaType.TEXT_EVENT_STREAM));
        var definition = new LlmTurn.ToolDefinition("search_places", "search",
                com.yollo.TravelMate.domain.conversation.tool.SearchPlacesContract.parameters(), LlmTurn.SchemaMode.OPTIONAL_FIELDS);
        var messages = List.of(LlmMessage.text(LlmMessage.Role.USER, "question"));
        if (category.equals("관광지")) {
            assertEquals(arguments.toString(), client.chat(messages, List.of(definition)).toolCalls().get(0).arguments());
        } else {
            assertThrows(IllegalArgumentException.class, () -> client.chat(messages, List.of(definition)));
            verify(budget).halt(isNull());
        }
        server.verify();
    }

    @Test
    void truncatedStreamCannotTurnPartialArgumentsIntoAnExecutableTool() throws Exception {
        String partial = frame("response.function_call_arguments.delta", "delta", "{\"query\":");
        try (var input = new java.io.ByteArrayInputStream(partial.getBytes(StandardCharsets.UTF_8))) {
            assertThrows(IOException.class, () -> OpenAiResponseStream.read(input, ignored -> fail("Tool JSON is not answer text")));
        }
    }

    @Test
    void providerFailureDoesNotReturnACompletedTurn() throws Exception {
        try (var input = new java.io.ByteArrayInputStream(
                frame("response.failed", "response", mapper.createObjectNode()).getBytes(StandardCharsets.UTF_8))) {
            assertThrows(IOException.class, () -> OpenAiResponseStream.read(input, ignored -> {}));
        }
    }

    @Test
    void contextOverflowBlocksStreamingInferenceBeforeDispatch() {
        var builder = RestClient.builder().baseUrl("https://mock.invalid/v1");
        var server = MockRestServiceServer.bindTo(builder).build();
        var limits = TokenBudget.Limits.builder().provider(LlmProvider.OPENAI).model("gpt-mock")
                .contextTokens(100).outputReservation(20).modelOutputLimit(100)
                .limitsModel("gpt-mock").limitsSource("MOCK").build();
        var client = new OpenAiLlmClient(builder.build(), "mock-key", limits,
                new LlmCallGuard(mapper, mock(ExecutionRecorder.class)));
        server.expect(requestTo("https://mock.invalid/v1/responses/input_tokens"))
                .andRespond(withSuccess("{\"object\":\"response.input_tokens\",\"input_tokens\":81}", MediaType.APPLICATION_JSON));
        assertThrows(TokenBudgetException.class, () -> client.chatStream(
                List.of(LlmMessage.text(LlmMessage.Role.USER, "question")), List.of(), ignored -> fail()));
        server.verify();
    }
}
