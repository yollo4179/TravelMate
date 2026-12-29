package com.yollo.TravelMate.domain.place.data.internal;

/**
 * 카드에만 보이는 장소 정보. 검색 결과의 설명에는 색인용 문구가 붙어 있어 원본 설명을 따로 읽는다.
 *
 * @param sourceCategory TourAPI 분류 이름
 * @param introduction 앞에 붙은 분류 이름을 뺀 소개
 * @param visitCondition 공식 자료로 확인한 방문 조건, 없으면 null
 * @param outdatedSentence 공식 자료로 지금은 맞지 않다고 확인해 소개에서 뺀 문장, 없으면 null
 */
public record PlaceCard(
        long placeId,
        String sourceCategory,
        String introduction,
        VisitCondition visitCondition,
        String outdatedSentence
) {
    public record VisitCondition(
            Type type,
            String quote,
            String source,
            String sourceUrl
    ) {}

    public enum Type { RESERVATION_REQUIRED, MEMBERS_ONLY }
}
