package com.yollo.TravelMate.domain.conversation.service;

/** LLM이 충족이라고 고른 근거를 한 번 더 확인하는 방법. */
public enum SupportCheckMethod {
    /** 리랭커 점수가 기준을 넘는 문장만 남긴다. */
    RERANKER,
    /** 별도 LLM 호출로 근거가 조건에 맞는지 다시 묻는다. 유료다. */
    SECOND_JUDGMENT,
    /** 다시 확인하지 않고 1차 판정을 그대로 쓴다. */
    NONE
}
