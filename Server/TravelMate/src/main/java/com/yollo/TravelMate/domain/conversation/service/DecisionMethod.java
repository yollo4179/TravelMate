package com.yollo.TravelMate.domain.conversation.service;

/** 검색한 장소 가운데 추천할 곳을 정하는 방법. */
public enum DecisionMethod {
    /** 판정, 근거 확인, 조건 이름표, 새 구역을 단계마다 나누어 묻는다. */
    STAGED(RecommendationEvidence.JUDGED_PLACES),
    /** 조건 나누기, 근거, 추천 순서를 LLM 호출 한 번으로 받고 사실만 코드로 확인한다. */
    SINGLE_CALL(15);

    private final int candidates;

    DecisionMethod(int candidates) {
        this.candidates = candidates;
    }

    /** 검색에서 넘겨받을 장소 수. */
    int candidates() {
        return candidates;
    }
}
