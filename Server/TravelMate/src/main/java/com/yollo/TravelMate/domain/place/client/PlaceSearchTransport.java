package com.yollo.TravelMate.domain.place.client;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;

/**
 * 검색 서버에 추천 검색을 보내고 결과를 받는 전달 방식.
 * 구현은 Kind 하나씩을 맡고, PlaceSemanticSearchClient가 설정값에 맞는 하나만 골라 쓴다.
 */
public interface PlaceSearchTransport {

    /** travelmate.search.transport 설정값. */
    enum Kind { KAFKA, GRPC }

    boolean supports(Kind kind);

    List<PlaceSemanticSearchResult> execute(PlaceSearchQuery query);

    /** 장소마다 검색 서버가 가진 설명과 후기 원문 전부. 모르는 장소는 빠진다. */
    default Map<Long, List<String>> placeTexts(Collection<Long> placeIds) {
        throw new UnsupportedOperationException("장소 원문은 gRPC로만 읽을 수 있습니다.");
    }
}
