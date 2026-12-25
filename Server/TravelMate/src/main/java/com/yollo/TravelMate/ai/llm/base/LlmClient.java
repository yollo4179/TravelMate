package com.yollo.TravelMate.ai.llm.base;

import java.util.List;
import java.util.function.Consumer;

public interface LlmClient {
    String generate(String systemPrompt, String userPrompt);

    LlmTurn chat(List<LlmMessage> messages, List<LlmTurn.ToolDefinition> tools);

    /** Providers without native schema enforcement keep their plain chat path; the caller still validates the JSON. */
    default LlmTurn chat(List<LlmMessage> messages, List<LlmTurn.ToolDefinition> tools, StructuredOutput output) {
        return chat(messages, tools);
    }

    /**
     * 답변 글자 조각을 onTextDelta로 넘기며 대화 호출을 한다.
     * 스트리밍을 지원하지 않는 공급자는 기본 구현대로 한 번에 받은 뒤 전체 답변을 조각 하나로 넘긴다.
     */
    default LlmTurn chatStream(
            List<LlmMessage> messages,
            List<LlmTurn.ToolDefinition> tools,
            Consumer<String> onTextDelta
    ) {
        var completion = chat(messages, tools);
        if (completion != null && completion.content() != null) onTextDelta.accept(completion.content());
        return completion;
    }

    /**
     * 응답 스키마(StructuredOutput)를 강제한 호출을 스트리밍한다. 조각은 스키마 JSON이 만들어지는 대로의 원문이다.
     * 스트리밍을 지원하지 않는 공급자는 한 번에 받은 뒤 전체 JSON을 조각 하나로 넘긴다.
     */
    default LlmTurn chatStream(
            List<LlmMessage> messages,
            List<LlmTurn.ToolDefinition> tools,
            StructuredOutput output,
            Consumer<String> onTextDelta
    ) {
        var completion = chat(messages, tools, output);
        if (completion != null && completion.content() != null) onTextDelta.accept(completion.content());
        return completion;
    }
}
