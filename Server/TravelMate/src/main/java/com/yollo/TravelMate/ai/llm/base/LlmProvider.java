package com.yollo.TravelMate.ai.llm.base;

public enum LlmProvider {
    QWEN(false),
    OPENAI(true);

    /** 부를 때마다 돈이 드는지. */
    private final boolean billed;

    LlmProvider(boolean billed) {
        this.billed = billed;
    }

    public boolean billed() {
        return billed;
    }
}
