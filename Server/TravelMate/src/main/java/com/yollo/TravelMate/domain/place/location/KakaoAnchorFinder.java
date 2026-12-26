package com.yollo.TravelMate.domain.place.location;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.place.client.KakaoLocalApiClient;
import com.yollo.TravelMate.domain.place.data.internal.LegalDistrict;
import com.yollo.TravelMate.domain.place.data.response.KakaoPlaceResponseDto;
import com.yollo.TravelMate.domain.place.repository.AnchorPlaceRepository;
import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;
import com.yollo.TravelMate.domain.route.util.GeoDistance;

import lombok.RequiredArgsConstructor;

/**
 * 우리 장소 DB에 없는 기준 위치를 카카오 키워드 검색으로 그때그때 찾는다.
 * 카카오가 준 좌표와 주소는 부른 쪽이 그 요청 안에서만 쓰고 DB, 로그, 캐시, LLM 입력에 남기지 않는다.
 */
@Component
@RequiredArgsConstructor
public class KakaoAnchorFinder {

    private static final Logger log = LoggerFactory.getLogger(KakaoAnchorFinder.class);

    private static final int MAX_CHOICES = 5;
    /** 서울역은 노선별 역이 400m 넘게 떨어져 있고, 이름만 같은 두 신촌역은 700m 떨어져 있다. */
    private static final int SAME_STATION_METERS = 500;
    private static final String SUBWAY = "지하철,전철";
    private static final String SUBWAY_EXIT = "지하철출구";
    private static final String RAILWAY_STATION = "기차역";
    private static final String NEARBY_WORD = "^(이근처|근처|주변|가까운)";
    /** 특정 장소가 아니라 종류를 뜻하는 말. 카카오는 "카페"로도 아무 카페나 돌려주므로 부르기 전에 막는다. */
    private static final Set<String> KINDS = Set.of(
            "카페", "커피숍", "식당", "맛집", "음식점", "술집", "빵집", "편의점", "마트", "백화점", "시장", "은행", "병원", "약국",
            "주차장", "주유소", "화장실", "호텔", "숙소", "학교", "대학교", "도서관", "서점", "박물관", "미술관", "전시관", "영화관", "공연장",
            "공원", "산", "강", "절", "궁", "궁궐", "성당", "교회", "관광지", "역", "지하철", "지하철역", "전철역", "기차역", "정류장", "버스정류장"
    );

    private final KakaoLocalApiClient kakao;
    private final LegalDistrictRepository legalDistricts;

    record Candidate(
            String id,
            String name,
            String city,
            GeoPoint center
    ) {
        @Override
        public String toString() {
            return "Candidate[" + id + "]";
        }
    }

    /** exact가 false면 이름이 비슷할 뿐이라, 하나여도 사용자에게 확인받아야 한다. */
    record Found(
            List<Candidate> places,
            boolean exact
    ) {}

    public record Choice(
            String kakaoPlaceId,
            String name,
            String city
    ) {}

    Found find(
            String name,
            String city
    ) {
        String spoken = AnchorPlaceRepository.normalize(name);
        if (KINDS.contains(spoken.replaceFirst(NEARBY_WORD, ""))) throw new LocationSearchStoppedException(LocationSearchStatus.PLACE_NOT_FOUND);
        List<KakaoPlaceResponseDto> results = search(name);
        List<KakaoPlaceResponseDto> exact = exact(results, spoken);
        List<KakaoPlaceResponseDto> named = exact.isEmpty()
                ? results.stream().filter(place -> similar(AnchorPlaceRepository.normalize(place.placeName()), spoken)).toList()
                : exact;
        if (named.isEmpty()) throw new LocationSearchStoppedException(LocationSearchStatus.PLACE_NOT_FOUND);
        List<KakaoPlaceResponseDto> covered = covered(named);
        if (covered.isEmpty()) throw new LocationSearchStoppedException(LocationSearchStatus.OUTSIDE_COVERAGE);
        List<Candidate> places = distinct(covered, exact.isEmpty()).stream()
                .map(place -> new Candidate(place.kakaoPlaceId(), place.placeName(), district(place), center(place)))
                .toList();
        return new Found(inCity(places, city), !exact.isEmpty());
    }

    /** 결과를 보여 줄 때 거리를 다시 재기 위한 좌표. 카카오가 응답하지 않으면 비어 있다. */
    public Optional<GeoPoint> center(KakaoAnchor anchor) {
        return lookUp(anchor).filter(place -> place.id().equals(anchor.placeId())).map(Candidate::center).findFirst();
    }

    /** 고르지 않은 기준 위치의 후보. 카카오가 응답하지 않으면 비어 있다. */
    public List<Choice> choices(KakaoAnchor anchor) {
        return lookUp(anchor).limit(MAX_CHOICES).map(place -> new Choice(place.id(), place.name(), place.city())).toList();
    }

    private Stream<Candidate> lookUp(KakaoAnchor anchor) {
        try {
            return find(anchor.name(), anchor.city()).places().stream();
        } catch (LocationSearchStoppedException stop) {
            return Stream.empty();
        }
    }

    private List<KakaoPlaceResponseDto> search(String name) {
        try {
            return kakao.searchByKeyword(name);
        } catch (RuntimeException exception) {
            // 예외 메시지에 요청 주소나 응답이 들어 있을 수 있어 종류만 남긴다.
            log.warn("카카오 장소 검색 실패: {}", exception.getClass().getSimpleName());
            throw new LocationSearchStoppedException(LocationSearchStatus.LOCATION_LOOKUP_FAILED);
        }
    }

    /** 역 이름이 맞으면 같은 이름의 식당이나 건물보다 역을 쓴다. */
    private static List<KakaoPlaceResponseDto> exact(
            List<KakaoPlaceResponseDto> results,
            String spoken
    ) {
        // "이화여대"처럼 줄여 말한 대학 이름을 편다.
        Set<String> names = Set.copyOf(List.of(spoken, spoken.replaceFirst("여대$", "여자대학교").replaceFirst("대$", "대학교")));
        List<KakaoPlaceResponseDto> matched = results.stream()
                .filter(place -> names.contains(AnchorPlaceRepository.normalize(place.placeName()))
                        || names.contains(AnchorPlaceRepository.normalize(spokenName(place))))
                .toList();
        List<KakaoPlaceResponseDto> stations = matched.stream().filter(KakaoAnchorFinder::isStation).toList();
        return stations.isEmpty() ? matched : stations;
    }

    /** 이름에 들어 있거나("스타벅스 종로R점"), 줄여 말한 이름이다("이대" → "이화여자대학교"). */
    private static boolean similar(
            String placeName,
            String spoken
    ) {
        if (placeName.contains(spoken)) return true;
        if (placeName.charAt(0) != spoken.charAt(0)) return false;
        int matched = 0;
        for (int index = 0; index < placeName.length() && matched < spoken.length(); index++) {
            if (placeName.charAt(index) == spoken.charAt(matched)) matched++;
        }
        return matched == spoken.length();
    }

    /** 환승역은 노선마다 따로 오므로 가까운 것끼리 하나로 묶는다. 비슷한 이름을 고를 때는 "○○ 후문"처럼 딸린 곳도 뺀다. */
    private static List<KakaoPlaceResponseDto> distinct(
            List<KakaoPlaceResponseDto> places,
            boolean dropAttached
    ) {
        List<KakaoPlaceResponseDto> kept = new ArrayList<>();
        for (KakaoPlaceResponseDto place : places) {
            boolean repeated = kept.stream().anyMatch(earlier -> sameStation(earlier, place)
                    || dropAttached && !isStation(place) && AnchorPlaceRepository.normalize(place.placeName())
                            .startsWith(AnchorPlaceRepository.normalize(spokenName(earlier))));
            if (!repeated) kept.add(place);
        }
        return kept;
    }

    private static boolean sameStation(
            KakaoPlaceResponseDto left,
            KakaoPlaceResponseDto right
    ) {
        return isStation(left) && isStation(right) && spokenName(left).equals(spokenName(right))
                && GeoDistance.meters(left.latitude(), left.longitude(), right.latitude(), right.longitude()) <= SAME_STATION_METERS;
    }

    private static boolean isStation(KakaoPlaceResponseDto place) {
        return place.categoryName().contains(RAILWAY_STATION)
                || place.categoryName().contains(SUBWAY) && !place.categoryName().contains(SUBWAY_EXIT);
    }

    /** 카카오는 역 이름에 노선을 붙인다. "서울역 1호선" → "서울역", "강남역 2호선 11번출구" → "강남역 11번출구" */
    private static String spokenName(KakaoPlaceResponseDto place) {
        if (!place.categoryName().contains(SUBWAY)) return place.placeName();
        String[] words = place.placeName().split("\\s+");
        return place.categoryName().contains(SUBWAY_EXIT) ? words[0] + " " + words[words.length - 1] : words[0];
    }

    /** 코드표를 받아 둔 시·도만 추천할 수 있다. */
    private List<KakaoPlaceResponseDto> covered(List<KakaoPlaceResponseDto> places) {
        Set<String> regions = places.stream().map(KakaoAnchorFinder::region).distinct()
                .filter(region -> !legalDistricts.findCodes(region, null).isEmpty())
                .collect(Collectors.toSet());
        return places.stream().filter(place -> regions.contains(region(place))).toList();
    }

    private static List<Candidate> inCity(
            List<Candidate> places,
            String city
    ) {
        if (city == null) return places;
        List<Candidate> matched = places.stream().filter(place -> LegalDistrict.shortDistrictName(city).equals(place.city())).toList();
        return matched.isEmpty() ? places : matched;
    }

    private static String region(KakaoPlaceResponseDto place) {
        return LegalDistrict.shortRegionName(place.roadAddress().split("\\s+")[0]);
    }

    private static String district(KakaoPlaceResponseDto place) {
        String[] words = place.roadAddress().split("\\s+");
        return words.length < 2 ? "" : LegalDistrict.shortDistrictName(words[1]);
    }

    private static GeoPoint center(KakaoPlaceResponseDto place) {
        return GeoPoint.of(place.latitude(), place.longitude());
    }
}
