package com.yollo.TravelMate.domain.place.source.tourapi.client;

import java.util.List;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.yollo.TravelMate.domain.place.data.internal.LegalDistrict;
import com.yollo.TravelMate.domain.place.source.tourapi.code.TourApiFailureReason;

import lombok.RequiredArgsConstructor;

/** TourAPI 법정동 코드표(ldongCode2)에서 시도 하나의 시군구 목록을 받는다. */
@Component
@RequiredArgsConstructor
public class TourApiLegalDistrictClient {

    // 한 시도의 시군구는 가장 많은 경기도도 55개라 한 페이지로 충분하다. 넘치면 아래에서 실패시킨다.
    private static final int NUM_OF_ROWS = 100;

    private final TourApiResponseClient responseClient;
    private final TourApiUrlBuilder urlBuilder;

    public List<LegalDistrict> fetch(String regionCode) {
        var page = responseClient.fetch(urlBuilder.legalDistricts(regionCode, NUM_OF_ROWS));
        List<LegalDistrict> districts = page.items().stream().map(TourApiLegalDistrictClient::toDistrict).toList();
        boolean complete = !districts.isEmpty()
                && districts.size() == page.totalCount()
                && districts.stream().allMatch(district -> district.regionCode().equals(regionCode)
                        && !district.districtCode().isBlank()
                        && !district.regionName().isBlank()
                        && !district.districtName().isBlank());
        if (!complete) {
            throw TourApiCollectionException.builder()
                    .reason(TourApiFailureReason.INCONSISTENT_PAGE)
                    .rawResponse(page.rawResponse())
                    .build();
        }
        return districts;
    }

    private static LegalDistrict toDistrict(JsonNode node) {
        return new LegalDistrict(
                node.path("lDongRegnCd").asText().trim(),
                node.path("lDongSignguCd").asText().trim(),
                node.path("lDongRegnNm").asText().trim(),
                node.path("lDongSignguNm").asText().trim()
        );
    }
}
