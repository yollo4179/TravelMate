package com.yollo.TravelMate;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.*;
import com.yollo.TravelMate.config.observability.ExecutionObservationFilter;
import com.yollo.TravelMate.domain.conversation.controller.ConversationController;
import com.yollo.TravelMate.domain.conversation.data.ConversationStreamEvent;
import com.yollo.TravelMate.domain.conversation.service.ConversationService;
import com.yollo.TravelMate.domain.user.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ConversationStreamingControllerTest {
    @Test
    void observationFilterDoesNotBufferAnAuthenticatedStreamAndContextSurvivesAsyncHandoff() throws Exception {
        var mapper = new ObjectMapper();
        var service = mock(ConversationService.class);
        var firstFrame = new CompletableFuture<Void>();
        var releaseCompletion = new CompletableFuture<Void>();
        doAnswer(invocation -> {
            assertEquals("owner", invocation.getArgument(0));
            assertEquals(ObservationContext.Mode.MOCK, ObservationContext.capture().mode());
            Consumer<ConversationStreamEvent> progress = invocation.getArgument(3);
            progress.accept(new ConversationStreamEvent(ConversationStreamEvent.Type.STATUS, mapper.valueToTree("ACCEPTED")));
            firstFrame.complete(null);
            releaseCompletion.get(5, TimeUnit.SECONDS);
            progress.accept(new ConversationStreamEvent(ConversationStreamEvent.Type.COMPLETE,
                    mapper.createObjectNode().put("termination", "COMPLETED").put("message", "done")));
            return null;
        }).when(service).respond(anyString(), any(), any(), any());
        var mvc = MockMvcBuilders.standaloneSetup(new ConversationController(service))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .addFilters(new ExecutionObservationFilter(mock(ExecutionRecorder.class), mapper, ObservationContext.Mode.MOCK))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(User.builder().uid("owner").build(), null));
        try {
            var pending = mvc.perform(post("/api/v1/conversation/turns/stream")
                            .header("Idempotency-Key", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"message\":\"find a palace\"}"))
                    .andExpect(request().asyncStarted()).andReturn();
            firstFrame.get(5, TimeUnit.SECONDS);
            assertTrue(pending.getResponse().getContentAsString().contains("event: STATUS"),
                    "A flushed event must be visible before the service finishes");
            assertFalse(pending.getResponse().getContentAsString().contains("event: COMPLETE"));
            releaseCompletion.complete(null);
            pending.getAsyncResult(5000);
            mvc.perform(asyncDispatch(pending)).andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                    .andExpect(header().string("X-Accel-Buffering", "no"));
        } finally {
            releaseCompletion.complete(null);
            SecurityContextHolder.clearContext();
        }
    }
}
