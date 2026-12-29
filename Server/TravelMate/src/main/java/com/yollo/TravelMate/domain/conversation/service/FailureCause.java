package com.yollo.TravelMate.domain.conversation.service;

import java.util.Arrays;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.yollo.TravelMate.ai.llm.budget.ProviderRejectedException;
import com.yollo.TravelMate.ai.llm.budget.TokenBudgetException;

/** 실패 원인을 로그에 적을 한 줄로 만든다. 예외 문구에는 사용자의 말이나 좌표가 있을 수 있어 종류와 코드 위치만 적는다. */
final class FailureCause {

    private static final String OUR_CODE = "com.yollo.";

    private FailureCause() {}

    static String of(Throwable failure) {
        return Stream.iterate(failure, Objects::nonNull, Throwable::getCause).map(FailureCause::one).collect(Collectors.joining(" <- "));
    }

    private static String one(Throwable failure) {
        String place = Arrays.stream(failure.getStackTrace())
                .filter(frame -> frame.getClassName().startsWith(OUR_CODE))
                .findFirst()
                .map(frame -> "(" + frame.getFileName() + ":" + frame.getLineNumber() + ")")
                .orElse("");
        // 이 두 예외의 문구는 정해진 사유와 상태 코드뿐이다.
        boolean safeMessage = failure instanceof TokenBudgetException || failure instanceof ProviderRejectedException;
        return failure.getClass().getSimpleName() + place + (safeMessage ? " " + failure.getMessage() : "");
    }
}
