package com.yollo.TravelMate.domain.place.data.result;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import com.yollo.TravelMate.domain.place.data.internal.Sido;

/**
 * The regions and categories the place data actually holds. UNKNOWN means the server could not read them, and then
 * nothing is refused on coverage: the search runs as it did before the check existed.
 */
public record PlaceCoverage(
        List<Sido> regions,
        List<String> categories,
        Map<Sido, List<String>> cities
) {
    public static final PlaceCoverage UNKNOWN = new PlaceCoverage(List.of(), List.of());

    public PlaceCoverage {
        regions = List.copyOf(regions);
        categories = List.copyOf(categories);
        cities = Map.copyOf(cities);
    }

    public PlaceCoverage(
            List<Sido> regions,
            List<String> categories
    ) {
        this(regions, categories, Map.of());
    }

    /**
     * The app's region menu: every province from the Sido enum, so the menu is defined in one place. Only those the
     * data holds can be picked; when the data could not be read nothing is ruled out, as in the coverage check.
     */
    public List<Area> areas() {
        return Arrays.stream(Sido.values())
                .map(sido -> new Area(sido.label(), !known() || regions.contains(sido), cities.getOrDefault(sido, List.of())))
                .toList();
    }

    public record Area(
            String region,
            boolean available,
            List<String> cities
    ) {}

    public boolean known() {
        return !regions.isEmpty();
    }

    /** Only a known coverage can rule a region out. */
    public boolean excludes(Sido region) {
        return known() && region != null && !regions.contains(region);
    }

    /**
     * The district a user named, as places.city stores it ("종로구" and "종로" are both 종로). Without a region the
     * name must be unique across regions; 중구 exists in several cities, so it then resolves to nothing.
     */
    public Optional<District> district(
            Sido region,
            String spoken
    ) {
        if (spoken == null || spoken.isBlank()) return Optional.empty();
        var matches = cities.entrySet().stream()
                .filter(entry -> region == null || entry.getKey() == region)
                .flatMap(entry -> entry.getValue().stream()
                        .filter(city -> DISTRICT_SUFFIXES.stream().anyMatch(suffix -> spoken.strip().equals(city + suffix)))
                        .map(city -> new District(entry.getKey(), city)))
                .distinct()
                .toList();
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    /** 문장에 시·도나 자료에 있는 시·군·구 이름이 들어 있는지. 한 글자 구는 "중구"처럼 붙여 말한 것만 본다. */
    public boolean mentionsArea(String sentence) {
        return Stream.concat(
                Sido.labels().stream(),
                cities.values().stream().flatMap(List::stream).map(District::spoken)
        ).anyMatch(sentence::contains);
    }

    // places.city keeps the short form; users say it with or without the administrative suffix.
    private static final List<String> DISTRICT_SUFFIXES = List.of("", "구", "군", "시");

    public record District(
            Sido region,
            String city
    ) {
        /** 화면과 대사에 보이는 이름. 이미 시·군·구로 끝나면 그대로 둔다. shortcut: 서울에는 구만 있다. 시·군이 있는 지역을 넣으면 접미사도 저장한다. */
        public static String label(String city) {
            return city == null || city.length() > 1 && city.matches(".*[시군구]") ? city : city + "구";
        }

        /**
         * How a user says a stored district: "송파" reads as a place, but a one-letter name ("중") does not, and every
         * one-letter district in Korea is a 구 (중구, 동구, 서구, 남구, 북구).
         */
        public static String spoken(String city) {
            return city != null && city.length() == 1 ? city + "구" : city;
        }
    }

    public List<String> regionLabels() {
        return regions.stream().map(Sido::label).toList();
    }

    /** The form LiLi reads: the labels users and the data use, not enum names. */
    public Facts facts() {
        return new Facts(regionLabels(), categories);
    }

    public record Facts(
            List<String> regions,
            List<String> categories
    ) {}
}
