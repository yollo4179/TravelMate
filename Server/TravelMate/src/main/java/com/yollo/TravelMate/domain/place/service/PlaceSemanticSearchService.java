package com.yollo.TravelMate.domain.place.service;

import java.util.List;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchRequest;
import com.yollo.TravelMate.domain.place.enums.PlaceSearchCategories;
import jakarta.validation.Validation;

import org.springframework.stereotype.Service;

import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;
import com.yollo.TravelMate.domain.plan.data.request.PlanContext;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PlaceSemanticSearchService {

    public enum RankingMode {
        RERANKED,
        SEMANTIC_ONLY
    }

    private static final jakarta.validation.Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();
    private static final int MAX_SEARCH_LIMIT = 30;

    private final PlaceSemanticSearchClient placeSemanticSearchClient;

    public List<PlaceSemanticSearchResult> search(PlaceSearchRequest request) {
        return search(request, null);
    }

    public List<PlaceSemanticSearchResult> search(PlaceSearchRequest request, String spokenQuery) {
        PlaceSearchCategories.validate(request.category());
        if (!VALIDATOR.validate(request).isEmpty()) throw new IllegalArgumentException("Invalid search criteria");
        if (spokenQuery == null) {
            return placeSemanticSearchClient.search(
                    request.query(),
                    request.region(),
                    request.city(),
                    request.category(),
                    request.limit(),
                    request.area() == null ? null : request.area().toPlanArea(),
                    request.rankingMode(),
                    request.excludePlaceIds()
            );
        }
        return placeSemanticSearchClient.search(
                request.query(),
                request.region(),
                request.city(),
                request.category(),
                request.limit(),
                request.area() == null ? null : request.area().toPlanArea(),
                request.rankingMode(),
                request.excludePlaceIds(),
                spokenQuery
        );
    }

    public List<PlaceSemanticSearchResult> search(
            String query,
            String region,
            String city,
            String category,
            int limit
    ) {
        return search(query, region, city, category, limit, null, RankingMode.RERANKED);
    }

    public List<PlaceSemanticSearchResult> search(
            String query,
            String region,
            String city,
            String category,
            int limit,
            PlanContext.Area area
    ) {
        return search(query, region, city, category, limit, area, RankingMode.RERANKED);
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
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("검색어는 비어 있을 수 없습니다.");
        }
        if (limit < 1 || limit > MAX_SEARCH_LIMIT) {
            throw new IllegalArgumentException("검색 결과 수는 1 이상 " + MAX_SEARCH_LIMIT + " 이하여야 합니다.");
        }
        PlaceSearchCategories.validate(category);
        return placeSemanticSearchClient.search(query, region, city, category, limit, area, rankingMode);
    }
}
