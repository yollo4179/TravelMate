package com.yollo.TravelMate.domain.place.data.internal;

/** TourAPI 법정동 코드표의 시군구 하나. 코드와 이름은 항상 코드표에서 받고 코드에 적지 않는다. */
public record LegalDistrict(
        String regionCode,
        String districtCode,
        String regionName,
        String districtName
) {
    private static final String REGION_SUFFIX = "(통합특별시|특별자치시|특별자치도|특별시|광역시|도)$";
    private static final String DISTRICT_SUFFIX = "(시|군|구)$";

    public String code() {
        return regionCode + districtCode;
    }

    // shortcut: 충청북도는 '충청북'이 된다. 전국을 켤 때 '충북' 같은 줄임말을 legal_district_names에 넣는다.
    /** 서울특별시 → 서울. places.region과 같은 모양이다. */
    public static String shortRegionName(String regionName) {
        return regionName.replaceAll(REGION_SUFFIX, "");
    }

    /** 종로구 → 종로, 고양시 덕양구 → 고양. places.city와 같은 모양이다. */
    public static String shortDistrictName(String districtName) {
        return districtName.split("\\s+")[0].replaceAll(DISTRICT_SUFFIX, "");
    }
}
