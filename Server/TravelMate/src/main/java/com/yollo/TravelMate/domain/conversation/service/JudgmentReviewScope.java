package com.yollo.TravelMate.domain.conversation.service;

/** 상위 장소를 판정할 때 넣는 방문 후기의 범위. */
public enum JudgmentReviewScope {
    /** 검색이 순위를 매기며 고른 관련 후기만 쓴다. 장소마다 최대 1개다. */
    NEAREST,
    /** 저장된 후기를 질문과 가까운 순서로 넣는다. */
    ALL
}
