package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;

import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;

public interface SupportCheckStrategy {
    boolean supports(SupportCheckMethod method);

    /** 충족한 조건 가운데 근거가 그 조건을 말하지 않는 것을 근거 없음으로 바꾼다. */
    List<JudgedPlace> execute(List<JudgedPlace> places);
}
