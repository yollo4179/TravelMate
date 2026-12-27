package com.yollo.TravelMate.domain.conversation.service;

import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;

/** 누구에게 맞는지를 보고 판정하는가. */
public enum JudgmentStandard {
    GENERAL(LiliPrompts.Prompt.JUDGMENT),
    /** 몸 상태나 돌봄이 필요한 사람을 말한 질문. 그 사람에게 부담이 적다는 직접적인 말만 근거로 본다. */
    BODY_CONDITION(LiliPrompts.Prompt.JUDGMENT_BODY_CONDITION);

    private final LiliPrompts.Prompt prompt;

    JudgmentStandard(LiliPrompts.Prompt prompt) {
        this.prompt = prompt;
    }

    LiliPrompts.Prompt prompt() {
        return prompt;
    }
}
