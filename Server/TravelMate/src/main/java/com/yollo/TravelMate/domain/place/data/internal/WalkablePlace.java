package com.yollo.TravelMate.domain.place.data.internal;

/**
 * 다닐 수 있다고 자료에 직접 적힌 장소.
 *
 * @param fact 자료에서 그대로 옮긴 말
 */
public record WalkablePlace(
        long placeId,
        Basis basis,
        String fact
) {
    /** 근거가 적힌 자료. */
    public enum Basis {
        OFFICIAL("한국관광공사 무장애 정보"),
        DESCRIPTION("소개 글"),
        REVIEW("다녀온 사람의 후기");

        private final String label;

        Basis(String label) {
            this.label = label;
        }
    }

    /** 다닐 수 있는지는 사람마다 달라, 풀어 쓰지 않고 적힌 말만 보여 준다. */
    public String cardText() {
        return "%s: “%s”".formatted(basis.label, fact);
    }
}
