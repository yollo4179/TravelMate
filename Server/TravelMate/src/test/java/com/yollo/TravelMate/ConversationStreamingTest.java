package com.yollo.TravelMate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.*;
import com.yollo.TravelMate.domain.conversation.data.*;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.*;
import com.yollo.TravelMate.domain.conversation.service.*;
import com.yollo.TravelMate.domain.conversation.tool.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConversationStreamingTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final ConversationToolRegistry registry = mock(ConversationToolRegistry.class);
    private final ConversationToolExecutor executor = mock(ConversationToolExecutor.class);

    private ConversationService service() {
        when(registry.definitions()).thenReturn(List.of());
        return new ConversationService(
                llm,
                registry,
                executor,
                new ConversationAnswerRenderer(mapper),
                mapper,
                2,
                1,
                new ConversationEvidencePreparation(List.of()));
    }

    @Test
    void sendsVerifiedPlacesBeforeStartingFinalExplanationAndCompletesWithValidatedJson() throws Exception {
        List<ConversationStreamEvent> progress = new ArrayList<>();
        var counter = new AtomicInteger();
        var places = mapper.readTree("[{\"placeId\":378,\"name\":\"palace\"}]");
        var result = ConversationTool.Result.builder().type(ResultType.PLACES).publicData(places)
                .modelData(mapper.createObjectNode()).build();
        when(executor.execute(any(), any(), any())).thenReturn(new ConversationToolExecutor.Executed(result, ToolStatus.SUCCEEDED));
        when(llm.chatStream(anyList(), anyList(), any())).thenAnswer(invocation -> {
            // develop의 계약: 도구 호출과 함께 REASSESS를 보내야 결과를 받은 뒤 설명 턴으로 이어진다(빈 내용은 결과만 반환).
            if (counter.getAndIncrement() == 0) return LlmTurn.builder().content("{\"afterTool\":\"REASSESS\"}")
                    .toolCalls(List.of(new LlmTurn.ToolCall("call-1", "search_places", "{}"))).build();
            assertTrue(progress.stream().anyMatch(event -> event.type() == ConversationStreamEvent.Type.RESULT
                    && event.payload().get("data").equals(places)));
            Consumer<String> deltas = invocation.getArgument(2);
            deltas.accept("{\"message\":\"found");
            deltas.accept("\",\"citations\":[]}");
            return LlmTurn.builder().content("{\"message\":\"found\",\"citations\":[]}").toolCalls(List.of()).build();
        });
        var response = service().respond("owner", UUID.randomUUID(), new ConversationRequest("find", null, List.of()), progress::add);
        assertEquals(Termination.COMPLETED, response.termination());
        assertEquals("found", response.message());
        assertEquals(ConversationStreamEvent.Type.STATUS, progress.get(0).type());
        assertEquals(ConversationStreamEvent.Type.COMPLETE, progress.get(progress.size() - 1).type());
        assertEquals(2, progress.stream().filter(event -> event.type() == ConversationStreamEvent.Type.ANSWER_DELTA).count());
        verify(llm, times(2)).chatStream(anyList(), anyList(), any());
        verify(llm, never()).chat(anyList(), anyList());
    }

    @Test
    void disconnectBeforeSearchDoesNotExecuteTheToolOrStartAnotherPaidTurn() {
        when(llm.chatStream(anyList(), anyList(), any())).thenReturn(LlmTurn.builder().content("")
                .toolCalls(List.of(new LlmTurn.ToolCall("call-1", "search_places", "{}"))).build());
        assertThrows(java.io.UncheckedIOException.class, () -> service().respond(
                "owner", UUID.randomUUID(), new ConversationRequest("find", null, List.of()), event -> {
                    if (event.type() == ConversationStreamEvent.Type.STATUS && event.payload().asText().equals("SEARCHING")) {
                        throw new java.io.UncheckedIOException(new java.io.IOException("Disconnected"));
                    }
                }));
        verifyNoInteractions(executor);
        verify(llm).chatStream(anyList(), anyList(), any());
    }
}
