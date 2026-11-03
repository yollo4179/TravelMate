package com.yollo.TravelMate.ai.llm.base;

import java.util.List;
import java.util.function.Consumer;

public interface LlmClient {
    String generate(String systemPrompt, String userPrompt);

    LlmTurn chat(List<LlmMessage> messages, List<LlmTurn.ToolDefinition> tools);

    default LlmTurn chatStream(
            List<LlmMessage> messages,
            List<LlmTurn.ToolDefinition> tools,
            Consumer<String> onTextDelta
    ) {
        var completion = chat(messages, tools);
        if (completion != null && completion.content() != null) onTextDelta.accept(completion.content());
        return completion;
    }
}
