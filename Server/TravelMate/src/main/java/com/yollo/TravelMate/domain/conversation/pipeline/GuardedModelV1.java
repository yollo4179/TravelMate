package com.yollo.TravelMate.domain.conversation.pipeline;

import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class GuardedModelV1 implements ModelModule {
    private final LlmClient client;

    @Override
    public boolean supports(Version version) {
        return version == Version.GUARDED_V1;
    }

    @Override
    public LlmTurn execute(Input input, ConversationModuleConfig config) {
        // Keep provider selection, exact counting, reservations and usage accounting on the existing path.
        // 조각을 받을 곳이 있으면 스트리밍한다. 스키마 강제 호출이면 스키마를 지킨 채 스트리밍한다.
        if (input.onTextDelta() != null) {
            return input.output() == null
                    ? client.chatStream(input.messages(), input.tools(), input.onTextDelta())
                    : client.chatStream(input.messages(), input.tools(), input.output(), input.onTextDelta());
        }
        if (input.output() == null) return client.chat(input.messages(), input.tools());
        return client.chat(input.messages(), input.tools(), input.output());
    }
}
