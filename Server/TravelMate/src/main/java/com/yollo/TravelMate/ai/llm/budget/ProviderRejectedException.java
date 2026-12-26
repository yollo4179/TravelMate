package com.yollo.TravelMate.ai.llm.budget;

/** 공급자가 오류 상태로 답해 청구되지 않은 호출. 문구에는 상태와 오류 종류만 담는다. */
public class ProviderRejectedException extends IllegalStateException {
    public ProviderRejectedException(String message) {
        super(message);
    }
}
