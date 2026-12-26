package com.yollo.TravelMate.domain.place.source.tourapi.service;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.yollo.TravelMate.domain.place.data.internal.LegalDistrict;
import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;
import com.yollo.TravelMate.domain.place.repository.PlaceCatalogRepository;
import com.yollo.TravelMate.domain.place.source.tourapi.client.TourApiLegalDistrictClient;
import com.yollo.TravelMate.domain.place.source.tourapi.client.TourApiPlaceDetailClient;
import com.yollo.TravelMate.domain.place.source.tourapi.client.TourApiPlaceDetailClient.TourApiCommonResult;
import com.yollo.TravelMate.domain.place.source.tourapi.client.TourApiPlaceDetailClient.TourApiInfoResult;
import com.yollo.TravelMate.domain.place.source.tourapi.client.TourApiPlaceListClient;
import com.yollo.TravelMate.domain.place.source.tourapi.client.TourApiPlaceListClient.TourApiListItem;
import com.yollo.TravelMate.domain.place.source.tourapi.client.TourApiPlaceListClient.TourApiListPage;
import com.yollo.TravelMate.domain.place.source.tourapi.code.TourContentType;
import com.yollo.TravelMate.domain.place.source.tourapi.repository.TourPlaceRawRepository;

import lombok.RequiredArgsConstructor;

/**
 * 1단계: TourAPI를 호출해서 원본 JSON을 tour_api_raw에 그대로 저장만 한다.
 * description 조립, 임베딩, places 적재는 TourPlaceIndexingService가 담당합니다.
 * TourAPI가 일 1,000건 트래픽 제한이라 가공 로직을 바꿀 때마다 재수집하지 않기 위해 분리했다.
 */
@Service
@RequiredArgsConstructor
public class TourPlaceRawCollectionService {

    private static final Logger log = LoggerFactory.getLogger(TourPlaceRawCollectionService.class);

    private final TourApiPlaceListClient listClient;
    private final TourApiPlaceDetailClient detailClient;
    private final TourApiLegalDistrictClient legalDistrictClient;
    private final LegalDistrictRepository legalDistrictRepository;
    private final PlaceCatalogRepository placeCatalogRepository;
    private final TourPlaceRawRepository rawRepository;

    private static final int NUM_OF_ROWS = 100;

    /** regionCodes가 null이면 코드표를 받아 둔 시도만 수집한다. 새 시도는 코드를 한 번 지정하면 그때부터 포함된다. */
    public CollectRawResult collectRaw(
            List<String> regionCodes,
            List<TourContentType> typeFilter
    ) {
        List<String> regions = (regionCodes != null) ? regionCodes : legalDistrictRepository.regionCodes();
        List<TourContentType> types = (typeFilter != null) ? typeFilter : List.of(TourContentType.values());

        RawCounts counts = new RawCounts();
        for (String regionCode : regions) {
            syncDistricts(regionCode);
            for (TourContentType type : types) {
                collectRawOne(regionCode, null, type, counts, 1, NUM_OF_ROWS);
            }
        }
        return counts.toResult();
    }

    /**
     * 오버로드 - 시군구 단위 세부지역 수집.
     * 구가 있는 시(수원시 등)는 구 코드로 지정해야 한다. TourAPI가 시 코드로는 0건을 준다.
     */
    public CollectRawResult collectRaw(
            String regionCode,
            List<String> districtCodes,
            List<TourContentType> typeFilter
    ) {
        List<TourContentType> types = (typeFilter != null) ? typeFilter : List.of(TourContentType.values());
        Set<String> knownDistrictCodes = syncDistricts(regionCode);
        districtCodes.forEach(districtCode -> requireKnown(districtCode, knownDistrictCodes));

        RawCounts counts = new RawCounts();
        for (String districtCode : districtCodes) {
            for (TourContentType type : types) {
                collectRawOne(regionCode, districtCode, type, counts, 1, NUM_OF_ROWS);
            }
        }
        return counts.toResult();
    }

    /**
     * 단일 지역(+시군구)·타입에 대해 특정 페이지부터 이어서 raw 수집.
     * 이전 수집이 쿼터 소진 등으로 중간에 끊겼을 때, 1페이지부터 다시 훑지 않고
     * 끊긴 지점(startPage)부터 바로 재개하기 위한 용도.
     * districtCode가 null이면 지역(시도) 전체 기준으로 페이지를 넘긴다.
     */
    public CollectRawResult collectRawFromPage(
            String regionCode,
            String districtCode,
            TourContentType type,
            int startPage,
            int numOfRows
    ) {
        Set<String> knownDistrictCodes = syncDistricts(regionCode);
        if (districtCode != null) {
            requireKnown(districtCode, knownDistrictCodes);
        }
        RawCounts counts = new RawCounts();
        collectRawOne(regionCode, districtCode, type, counts, startPage, numOfRows);
        return counts.toResult();
    }

    /** 장소가 가리킬 코드가 먼저 있어야 하고, 행정구역 개편도 따라가야 해서 수집할 때마다 코드표를 다시 받는다(호출 1번). */
    private Set<String> syncDistricts(String regionCode) {
        if (!regionCode.matches("[0-9]{2,5}")) {
            throw new IllegalArgumentException("시도 코드는 숫자 2~5자리입니다: " + regionCode);
        }
        List<LegalDistrict> districts = legalDistrictClient.fetch(regionCode);
        legalDistrictRepository.saveAll(districts);
        return districts.stream().map(LegalDistrict::districtCode).collect(Collectors.toSet());
    }

    private static void requireKnown(
            String districtCode,
            Set<String> knownDistrictCodes
    ) {
        if (!knownDistrictCodes.contains(districtCode)) {
            throw new IllegalArgumentException("TourAPI 코드표에 없는 시군구 코드입니다: " + districtCode);
        }
    }

    private void collectRawOne(
            String regionCode,
            String districtCode,
            TourContentType type,
            RawCounts counts,
            int startPage,
            int numOfRows
    ) {
        String label = (districtCode == null) ? regionCode : regionCode + " " + districtCode;

        TourApiListPage startPageResult = fetchPage(regionCode, districtCode, type, numOfRows, startPage);

        int totalCount = startPageResult.totalCount();
        if (totalCount == 0) {
            log.info("[{} - {}] 결과 없음 (startPage={})", label, type.getLabel(), startPage);
            return;
        }

        int totalPages = (int) Math.ceil((double) totalCount / numOfRows);
        if (startPage > totalPages) {
            log.info("[{} - {}] startPage({})가 totalPages({})보다 커서 수집할 게 없음", label, type.getLabel(), startPage, totalPages);
            return;
        }
        log.info("[{} - {}] 총 {}건, {}페이지 중 {}페이지부터 raw 수집 시작", label, type.getLabel(), totalCount, totalPages, startPage);

        for (int page = startPage; page <= totalPages; page++) {
            TourApiListPage listPage = (page == startPage)
                    ? startPageResult
                    : fetchPage(regionCode, districtCode, type, numOfRows, page);

            for (TourApiListItem item : listPage.items()) {
                counts.searched++;
                if (item.contentId() == null) continue;

                // 이미 raw로 저장했거나 이미 처리까지 끝난 항목이면 TourAPI 재호출 안 함 (쿼터 절약)
                if (rawRepository.exists(item.contentId()) || placeCatalogRepository.existsByTourContentId(item.contentId())) {
                    counts.skipped++;
                    if (item.legalDistrictCode() != null) {
                        counts.districtCodesFilled +=
                                placeCatalogRepository.updateLegalDistrictCode(item.contentId(), item.legalDistrictCode());
                    }
                    continue;
                }

                TourApiCommonResult common = detailClient.fetchCommon(item.contentId());
                TourApiInfoResult info = detailClient.fetchInfoItems(item.contentId(), item.contentTypeId());

                rawRepository.upsert(item.contentId(), item.contentTypeId(),
                        item.rawJson(), common.rawJson(), info.rawJson());
                counts.saved++;
            }
        }
    }

    private TourApiListPage fetchPage(
            String regionCode,
            String districtCode,
            TourContentType type,
            int numOfRows,
            int page
    ) {
        return (districtCode == null)
                ? listClient.fetchPage(regionCode, type.getContentTypeId(), numOfRows, page)
                : listClient.fetchPage(regionCode, districtCode, type.getContentTypeId(), numOfRows, page);
    }

    private static final class RawCounts {
        int searched;
        int saved;
        int skipped;
        int districtCodesFilled;

        CollectRawResult toResult() {
            return new CollectRawResult(searched, saved, skipped, districtCodesFilled);
        }
    }

    public record CollectRawResult(
            int searched,
            int saved,
            int skipped,
            int districtCodesFilled
    ) {}
}
