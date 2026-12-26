package com.yollo.TravelMate.domain.place.source.tourapi;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.yollo.TravelMate.domain.place.source.tourapi.support.PlaceNameSimilarity;

/** 서울 TourAPI 목록에 실제로 있는 이름 쌍. */
class PlaceNameSimilarityTest {

    @ParameterizedTest
    @CsvSource({
            "법룡사, 법룡사, true",
            "홍제폭포, 홍제천인공폭포, true",
            "무계원, 종로 무계원, true",
            "덕수궁, 덕수궁 대한문, true",
            "봉국사(서울), 경국사(서울), false",
            "경복궁, 한복남 경복궁점, false",
            "대각사(서울), 조계사(서울), false",
            "경복궁, 경희궁, false"
    })
    void suspectsOnlyNamesThatMayBeTheSamePlace(
            String name,
            String other,
            boolean similar
    ) {
        assertEquals(similar, PlaceNameSimilarity.isSimilar(name, other));
        assertEquals(similar, PlaceNameSimilarity.isSimilar(other, name));
    }
}
