package com.yollo.TravelMate.domain.conversation.service;

/** 검색한 장소 가운데 추천할 곳을 정하는 방법. */
public enum DecisionMethod {
    /** 판정, 근거 확인, 조건 이름표, 새 구역을 단계마다 나누어 묻는다. */
    STAGED(RecommendationEvidence.JUDGED_PLACES, "conversation/place-types-v1.json"),
    /** 조건 나누기와 장소마다의 등급을 LLM 호출 한 번으로 받고, 점수와 순서는 코드가 정한다. */
    SINGLE_CALL(15, "conversation/place-types-v2.json"),
    /** 조건을 먼저 나누고, 정해진 조건으로 5곳씩 함께 읽어 등급을 받는다. 점수와 순서는 SINGLE_CALL과 같다. */
    GROUPS_OF_5(15, "conversation/place-types-v2.json");

    private final int candidates;
    private final String placeTypes;

    DecisionMethod(
            int candidates,
            String placeTypes
    ) {
        this.candidates = candidates;
        this.placeTypes = placeTypes;
    }

    /** 검색에서 넘겨받을 장소 수. */
    int candidates() {
        return candidates;
    }

    /** LLM은 장소마다 등급만 고르고 추천할 곳은 코드가 정하는가. */
    boolean gradesPlaces() {
        return this != STAGED;
    }

    /** 장소 종류 표 파일. */
    String placeTypes() {
        return placeTypes;
    }
}
