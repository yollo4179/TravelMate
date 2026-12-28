package com.yollo.TravelMate.domain.conversation.service;

import java.util.Arrays;
import java.util.stream.Collectors;

/** 조건 하나가 장소의 자료에서 얼마나 확인되는가. LLM은 이것만 고르고 점수는 코드가 매긴다. */
enum ConditionGrade {
    DIRECT('D'),
    WEAK('W'),
    OPPOSED('A'),
    /** LLM은 적지 않는다. 적지 않은 조건이 모름이다. */
    UNKNOWN(null);

    private final Character code;

    ConditionGrade(Character code) {
        this.code = code;
    }

    boolean supports() {
        return this == DIRECT || this == WEAK;
    }

    static String codes() {
        return Arrays.stream(values()).filter(grade -> grade.code != null).map(grade -> grade.code.toString()).collect(Collectors.joining());
    }

    static ConditionGrade of(char code) {
        return Arrays.stream(values()).filter(grade -> grade.code != null && grade.code == code).findFirst().orElseThrow();
    }
}
