package com.yollo.TravelMate.domain.conversation.data;

/**
 * 몸 상태를 말한 질문에서 몸 상태를 뺀 나머지 바람. 다닐 수 있는지는 코드가 확인하므로 판정에는 이것만 넘긴다.
 *
 * @param message 사용자의 말에서 몸 상태를 뺀 문장
 * @param query 라우터의 검색어에서 몸 상태를 뺀 검색어
 */
public record RemainingWish(
        String message,
        String query
) {}
