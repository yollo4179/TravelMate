package com.yollo.TravelMate.domain.place.client;

import java.util.List;

import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;
import com.yollo.TravelMate.domain.plan.data.request.PlanContext;

/**
 * 전달 방식과 무관한 추천 검색 요청 한 건.
 *
 * @param query 사용자 질의
 * @param region 시·도 필터, 없으면 null
 * @param city 시·군·구 필터, 없으면 null
 * @param legalDistrictCodes region·city 이름을 바꾼 법정동 코드, 지역 필터가 없으면 비어 있다
 * @param category 장소 분류 필터, 없으면 null
 * @param limit 돌려받을 최대 장소 수
 * @param area 반경 필터, 없으면 null
 * @param rankingMode 리랭킹 적용 여부
 * @param excludePlaceIds 결과에서 뺄 장소 ID
 */
public record PlaceSearchQuery(
        String query,
        String region,
        String city,
        List<String> legalDistrictCodes,
        String category,
        int limit,
        PlanContext.Area area,
        RankingMode rankingMode,
        List<Long> excludePlaceIds,
        String spokenQuery
) {
    public PlaceSearchQuery(
            String query,
            String region,
            String city,
            List<String> legalDistrictCodes,
            String category,
            int limit,
            PlanContext.Area area,
            RankingMode rankingMode,
            List<Long> excludePlaceIds
    ) {
        this(query, region, city, legalDistrictCodes, category, limit, area, rankingMode, excludePlaceIds, null);
    }

    public PlaceSearchQuery {
        legalDistrictCodes = List.copyOf(legalDistrictCodes);
        excludePlaceIds = List.copyOf(excludePlaceIds);
    }
}
