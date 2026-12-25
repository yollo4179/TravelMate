package com.yollo.TravelMate.domain.place.client;

import java.util.List;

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
}
