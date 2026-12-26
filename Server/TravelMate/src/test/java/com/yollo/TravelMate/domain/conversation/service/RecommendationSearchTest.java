package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ClassPathResource;

import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationQueryParser;
import com.yollo.TravelMate.domain.place.location.LocationType;

class RecommendationSearchTest {

    @ParameterizedTest
    @CsvSource(nullValues = "-", textBlock = """
            조용히 쉴 곳, CURRENT_LOCATION, -,     -,    조용히 쉴 관광지,             조용히 쉴 곳
            가볼 만한 곳, ADMIN_AREA,       -,     종로, 종로 부모님과 가기 좋은 관광지, 부모님과 가기 좋은 관광지
            가볼 만한 곳, NAMED_PLACE,      창경궁, -,    창경궁 산책할 곳,             산책할 곳
            가볼 만한 곳, NAMED_PLACE,      미타사, -,    미타사,                      가볼 만한 곳
            """)
    void theConditionSurvivesWhenTheLocationParserDropsIt(
            String semanticQuery,
            LocationType type,
            String name,
            String city,
            String routedQuery,
            String expected
    ) {
        var spoken = new LocationQuery(
                semanticQuery,
                new LocationQuery.Location(type, name, city),
                new LocationQuery.Range(null, null, null, null),
                List.of()
        );
        assertThat(RecommendationSearch.wantedPlace(spoken, routedQuery)).isEqualTo(expected);
    }

    @Test
    void theNoFeaturePhraseIsTheOneThePromptAsksFor() throws Exception {
        assertThat(new ClassPathResource("conversation/prompts/v1-location-query-system.txt").getContentAsString(StandardCharsets.UTF_8))
                .contains("\"" + LocationQueryParser.NO_FEATURE + "\"");
    }
}
