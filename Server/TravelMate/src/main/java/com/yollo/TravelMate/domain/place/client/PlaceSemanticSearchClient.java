package com.yollo.TravelMate.domain.place.client;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.pipeline.ModuleSelection;
import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;
import com.yollo.TravelMate.domain.plan.data.request.PlanContext;

/**
 * 대화·일정·검색 API가 함께 쓰는 추천 검색 입구.
 * 설정(travelmate.search.transport)에 맞는 전달 방식 하나를 시작할 때 골라, 호출하는 쪽은 전달 방식을 모른다.
 */
@Component
public class PlaceSemanticSearchClient {

    private static final Logger log = LoggerFactory.getLogger(PlaceSemanticSearchClient.class);

    private final PlaceSearchTransport transport;
    private final PlaceSearchTransport.Kind kind;
    private final LegalDistrictRepository legalDistricts;

    public PlaceSemanticSearchClient(
            List<PlaceSearchTransport> transports,
            LegalDistrictRepository legalDistricts,
            @Value("${travelmate.search.transport:KAFKA}") PlaceSearchTransport.Kind kind
    ) {
        this.transport = ModuleSelection.requireOne(transports, candidate -> candidate.supports(kind), "place search transport");
        this.legalDistricts = legalDistricts;
        this.kind = kind;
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
        return search(query, region, city, category, limit, area, rankingMode, excludePlaceIds, null);
    }

    public List<PlaceSemanticSearchResult> search(
            String query,
            String region,
            String city,
            String category,
            int limit,
            PlanContext.Area area,
            RankingMode rankingMode,
            List<Long> excludePlaceIds,
            String spokenQuery
    ) {
        String regionName = blankToNull(region);
        String districtName = blankToNull(city);
        boolean regionRequested = regionName != null || districtName != null;
        List<String> legalDistrictCodes = regionRequested ? legalDistricts.findCodes(regionName, districtName) : List.of();
        if (regionRequested && legalDistrictCodes.isEmpty()) {
            // 지역 조건을 빼고 검색하면 다른 지역 장소가 나오므로 결과 없음으로 끝낸다. 코드표를 받지 않은 DB도 여기로 온다.
            log.warn("지역 이름에 맞는 법정동 코드가 없습니다: region={}, city={}", regionName, districtName);
            return List.of();
        }
        return transport.execute(new PlaceSearchQuery(
                query,
                regionName,
                districtName,
                legalDistrictCodes,
                category,
                limit,
                area,
                rankingMode,
                excludePlaceIds,
                kind == PlaceSearchTransport.Kind.GRPC ? blankToNull(spokenQuery) : null
        ));
    }

    /** 장소마다 검색에 쓰는 설명과 후기 원문 전부. */
    public Map<Long, List<String>> placeTexts(Collection<Long> placeIds) {
        return transport.placeTexts(placeIds);
    }

    /** 장소마다 저장된 방문 후기, 질문과 가까운 순서. */
    public Map<Long, List<SearchEvidenceChunk>> placeReviews(
            String query,
            Collection<Long> placeIds,
            int limitPerPlace
    ) {
        return transport.placeReviews(query, placeIds, limitPerPlace);
    }

    private static String blankToNull(String name) {
        return name == null || name.isBlank() ? null : name.strip();
    }
}
