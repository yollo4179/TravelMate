package com.yollo.TravelMate.ai.llm.budget;

import java.util.Set;

/** 공급자 계정의 크레딧이 없어 거절된 호출. 충전하기 전에는 다시 불러도 같으므로 속도 제한이나 연결 실패와 구분한다. */
public class ProviderCreditException extends ProviderRejectedException {
    private static final Set<String> CODES = Set.of(
            "insufficient_quota",
            "credit_balance_exhausted",
            "billing_hard_limit_reached"
    );

    public ProviderCreditException(String message) {
        super(message);
    }

    /** 일반 속도 제한도 같은 429라서 상태가 아니라 오류의 type과 code로 가른다. */
    public static boolean matches(
            String type,
            String code
    ) {
        return CODES.contains(type) || CODES.contains(code);
    }
}
