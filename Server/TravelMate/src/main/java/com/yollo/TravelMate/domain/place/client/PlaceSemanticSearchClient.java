package com.yollo.TravelMate.domain.place.client;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.pipeline.ModuleSelection;
import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;
import com.yollo.TravelMate.domain.plan.data.request.PlanContext;

/**
 * 대화·일정·검색 API가 함께 쓰는 추천 검색 입구.
 * 설정(travelmate.search.transport)에 맞는 전달 방식 하나를 시작할 때 골라, 호출하는 쪽은 전달 방식을 모른다.
 */
@Component
public class PlaceSemanticSearchClient {

    private final PlaceSearchTransport transport;

    public PlaceSemanticSearchClient(
            List<PlaceSearchTransport> transports,
            @Value("${travelmate.search.transport:KAFKA}") PlaceSearchTransport.Kind kind
    ) {
        this.transport = ModuleSelection.requireOne(transports, candidate -> candidate.supports(kind), "place search transport");
    }

    public List<PlaceSemanticSearchResult> search(
            String query,
            String region,
            String city,
            String category,
            int limit,
            PlanContext.Area area,
            RankingMode rankingMode
    ) {
        return search(query, region, city, category, limit, area, rankingMode, List.of());
    }

    public List<PlaceSemanticSearchResult> search(
            String query,
            String region,
            String city,
            String category,
            int limit,
            PlanContext.Area area,
            RankingMode rankingMode,
            List<Long> excludePlaceIds
    ) {
        return transport.execute(new PlaceSearchQuery(
                query,
                region,
                city,
                category,
                limit,
                area,
                rankingMode,
                excludePlaceIds
        ));
    }
}
