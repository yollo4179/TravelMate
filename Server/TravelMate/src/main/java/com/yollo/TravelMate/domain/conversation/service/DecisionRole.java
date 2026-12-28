package com.yollo.TravelMate.domain.conversation.service;

/** 사용자의 말에서 나눈 조건의 역할과, 등급마다의 점수. 반대이면 빠지는 역할은 빼는 점수가 없다. */
enum DecisionRole {
    PLACE_TYPE(0, 0, 0),
    REQUIRED(25, 10, 0),
    CORE(100, 40, 0),
    MODIFIER(5, 2, -5);

    private final int direct;
    private final int weak;
    private final int opposed;

    DecisionRole(
            int direct,
            int weak,
            int opposed
    ) {
        this.direct = direct;
        this.weak = weak;
        this.opposed = opposed;
    }

    int points(ConditionGrade grade) {
        return switch (grade) {
            case DIRECT -> direct;
            case WEAK -> weak;
            case OPPOSED -> opposed;
            case UNKNOWN -> 0;
        };
    }

    /** 반대라는 근거가 있으면 추천하지 않는다. */
    boolean mustNotBeOpposed() {
        return this == REQUIRED || this == CORE;
    }
}
