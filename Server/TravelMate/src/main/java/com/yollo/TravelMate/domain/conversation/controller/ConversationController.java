package com.yollo.TravelMate.domain.conversation.controller;

import java.util.UUID;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.service.ConversationService;
import com.yollo.TravelMate.domain.user.entity.User;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/conversation")
@RequiredArgsConstructor
public class ConversationController {
    private final ConversationService conversation;

    @PostMapping("/turns")
    public ConversationResponse respond(
            @AuthenticationPrincipal User user,
            @RequestHeader("Idempotency-Key") UUID turnKey,
            @Valid @RequestBody ConversationRequest request
    ) {
        return conversation.respond(user.getUid(), turnKey, request);
    }

    /**
     * 대화 한 턴을 SSE(text/event-stream)로 스트리밍한다.
     * 진행 단계·검색 결과·답변 조각·최종 응답을 ConversationStreamEvent 순서대로 {@code event:}/{@code data:} 프레임으로 보낸다.
     * 프록시가 모아 두지 않도록 버퍼링을 끄는 헤더를 붙인다.
     */
    @PostMapping(value = "/turns/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> stream(
            @AuthenticationPrincipal User user,
            @RequestHeader("Idempotency-Key") UUID turnKey,
            @Valid @RequestBody ConversationRequest request
    ) {
        String userUid = user.getUid();
        var captured = ObservationContext.capture();
        StreamingResponseBody body = output -> {
            try (var scope = ObservationContext.open(captured)) {
                long started = System.nanoTime();
                try {
                    conversation.respond(userUid, turnKey, request, event -> {
                        try {
                            String frame = "event: " + event.type().name() + "\ndata: "
                                    + event.payload() + "\n\n";
                            output.write(frame.getBytes(StandardCharsets.UTF_8));
                            output.flush();
                        } catch (java.io.IOException exception) {
                            throw new UncheckedIOException(exception);
                        }
                    });
                } finally {
                    var receipt = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                            .put("httpStatus", 200).put("streaming", true)
                            .put("durationMs", (System.nanoTime() - started) / 1_000_000.0);
                    ObservationContext.record(ObservationContext.Event.API_RESPONSE, receipt);
                }
            }
        };
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                .header("Cache-Control", "no-cache, no-transform")
                .header("X-Accel-Buffering", "no").body(body);
    }
}
