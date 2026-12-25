package com.yollo.TravelMate.domain.conversation.pipeline;

import java.util.List;
import java.util.function.Consumer;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;

public interface ModelModule {
    enum Version { GUARDED_V1 }

    /** output is null for the single-LLM path, whose answer schema the provider derives from the offered tools. */
    /**
     * 모델 호출 한 번의 입력.
     *
     * @param messages    대화 기록
     * @param tools       모델에게 제공할 도구 정의
     * @param output      강제할 응답 스키마. null이면 단일 LLM 경로(제공한 도구로 응답 형식이 정해짐)
     * @param onTextDelta 답변 글자 조각을 받을 곳. null이면 응답 전체를 한 번에 받는다
     */
    record Input(
            List<LlmMessage> messages,
            List<LlmTurn.ToolDefinition> tools,
            StructuredOutput output,
            Consumer<String> onTextDelta
    ) {
        public Input {
            messages = List.copyOf(messages);
            tools = List.copyOf(tools);
        }

        public Input(List<LlmMessage> messages, List<LlmTurn.ToolDefinition> tools, StructuredOutput output) {
            this(messages, tools, output, null);
        }

        public Input(List<LlmMessage> messages, List<LlmTurn.ToolDefinition> tools) {
            this(messages, tools, null, null);
        }
    }

    boolean supports(Version version);

    LlmTurn execute(Input input, ConversationModuleConfig config);
}
