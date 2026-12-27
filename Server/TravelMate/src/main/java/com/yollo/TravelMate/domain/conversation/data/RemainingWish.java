package com.yollo.TravelMate.domain.conversation.data;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 몸 상태를 말한 질문에서 몸 상태를 뺀 나머지 바람. 다닐 수 있는지는 코드가 확인하므로 판정에는 이것만 넘긴다.
 *
 * @param message 사용자의 말에서 몸 상태를 뺀 문장
 * @param query 라우터의 검색어에서 몸 상태를 뺀 검색어
 */
public record RemainingWish(
        String message,
        String query
) {
    private static final String ANY_PLACE_TEXT = "갈 만한 곳 알려줘";
    /** 몸 상태를 빼면 바람이 남지 않는 말. 빈 문장으로는 판정할 수 없다. */
    public static final RemainingWish ANY_PLACE = new RemainingWish(ANY_PLACE_TEXT, ANY_PLACE_TEXT);

    /** @param fallback LLM이 나머지 바람을 적지 않았을 때 쓸 것 */
    public static RemainingWish of(
            JsonNode answer,
            RemainingWish fallback
    ) {
        return new RemainingWish(
                textOr(answer.path("rest_message"), fallback.message()),
                textOr(answer.path("rest_query"), fallback.query())
        );
    }

    private static String textOr(
            JsonNode answered,
            String fallback
    ) {
        String text = answered.isNull() ? "" : answered.asText().strip();
        return text.isEmpty() ? fallback : text;
    }
}
