package com.yollo.TravelMate.domain.place.location;

import java.util.List;
import java.util.OptionalInt;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.route.client.StraightLineWalkTimeProvider;

/** 말한 범위를 반경으로 바꾼다. 숫자는 여기서만 정한다. */
@Component
class LocationRangePolicy {

    private static final int MIN_RADIUS_METERS = 1;
    private static final int MAX_RADIUS_METERS = 20_000;

    private final List<PhraseRadius> phrases;
    private final int nearbyMeters;
    private final List<Integer> expansionSteps;

    LocationRangePolicy(
            @Value("${travelmate.location.range.next-to-meters:500}") int nextToMeters,
            @Value("${travelmate.location.range.nearby-meters:1000}") int nearbyMeters,
            @Value("${travelmate.location.range.not-far-meters:2000}") int notFarMeters,
            @Value("${travelmate.location.range.expansion-steps:500,1000,2000,3000}") List<Integer> expansionSteps
    ) {
        this.phrases = List.of(
                new PhraseRadius(List.of("바로옆", "코앞"), nextToMeters),
                new PhraseRadius(List.of("멀지않"), notFarMeters)
        );
        this.nearbyMeters = nearbyMeters;
        this.expansionSteps = expansionSteps.stream().sorted().toList();
    }

    SearchRange resolve(LocationQuery.Range range) {
        if (range.distanceMeters() == null && range.walkMinutes() == null) return new SearchRange(phraseMeters(range.phrase()), null);
        // 거리와 도보 시간을 함께 말하면 둘 다 지킨다. 도보 반경은 실제로 갈 수 있는 곳을 미리 버리지 않게 우회를 빼지 않는다.
        int radius = Stream.of(range.distanceMeters(), walkRadius(range.walkMinutes()))
                .filter(meters -> meters != null)
                .mapToInt(Integer::intValue)
                .min()
                .getAsInt();
        if (radius < MIN_RADIUS_METERS || radius > MAX_RADIUS_METERS) {
            throw new LocationSearchStoppedException(LocationSearchStatus.INVALID_RANGE);
        }
        return new SearchRange(radius, range.walkMinutes());
    }

    /** 더 넓게 찾아 달라고 말했을 때의 반경. 제안하는 단계를 모두 지났으면 두 배로 넓힌다. */
    int wider(int radiusMeters) {
        return nextStep(radiusMeters).orElse(Math.min(radiusMeters * 2, MAX_RADIUS_METERS));
    }

    OptionalInt nextStep(int radiusMeters) {
        return expansionSteps.stream().mapToInt(Integer::intValue).filter(step -> step > radiusMeters).findFirst();
    }

    /** "근처", "가까운"과 범위를 말하지 않은 경우는 같은 기본값이라 따로 찾지 않는다. */
    private int phraseMeters(String phrase) {
        String compact = phrase == null ? "" : phrase.replaceAll("\\s+", "");
        return phrases.stream()
                .filter(candidate -> candidate.words().stream().anyMatch(compact::contains))
                .mapToInt(PhraseRadius::meters)
                .findFirst()
                .orElse(nearbyMeters);
    }

    private static Integer walkRadius(Integer walkMinutes) {
        return walkMinutes == null ? null : walkMinutes * StraightLineWalkTimeProvider.METERS_PER_MINUTE;
    }

    private record PhraseRadius(
            List<String> words,
            int meters
    ) {}
}
