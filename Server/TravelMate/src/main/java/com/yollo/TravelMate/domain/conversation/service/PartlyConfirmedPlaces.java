package com.yollo.TravelMate.domain.conversation.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote.Kind;
import com.yollo.TravelMate.domain.conversation.service.ConditionLevels.Level;
import com.yollo.TravelMate.domain.conversation.service.ConditionLevels.Part;
import com.yollo.TravelMate.domain.conversation.service.ConditionLevels.Split;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;

import jakarta.annotation.PreDestroy;

/** "조건은 확인하지 못한 곳"을 고른다. 확인된 곳을 고르는 일에는 끼어들지 않고, 여기서 실패하면 이 구역만 빠진다. */
@Component
public class PartlyConfirmedPlaces {
    private static final Logger log = LoggerFactory.getLogger(PartlyConfirmedPlaces.class);
    private static final int MAX_PLACES = 2;
    /** 확인된 곳이 이보다 많으면 이 구역을 보이지 않는다. */
    private static final int MAX_CONFIRMED_PLACES = 1;
    /** 장소 종류를 말하지 않았을 때, 하나를 확인하지 못해도 보여 줄 만한 조건의 수. */
    private static final int MIN_PREFERENCES_WITHOUT_TYPE = 2;
    /** 추천 작업은 둘까지 함께 돌고 작업마다 둘을 쓴다. 늦어서 버린 호출이 남아 있어도 다음 호출이 돌 자리를 둔다. */
    private static final int MAX_CALLS = 8;
    private static final long IDLE_SECONDS = 60;
    private static final Pattern NOT_LETTERS = Pattern.compile("[^\\p{L}\\p{N}]");
    private final ConditionLevels levels;
    private final RerankerSupportCheck supports;
    private final OpposingEvidence opposing;
    private final PlaceTypes types;
    private final PlaceCardRepository cards;
    private final ObjectMapper mapper;
    private final boolean enabled;
    private final Duration timeout;
    private final ExecutorService calls = new ThreadPoolExecutor(0, MAX_CALLS, IDLE_SECONDS, TimeUnit.SECONDS, new SynchronousQueue<>());

    /**
     * @param place 조건을 부분으로 바꿔 다시 확인한 장소
     * @param type 표로 확인한 장소 종류, 말하지 않았으면 null
     */
    record Shown(
            JudgedPlace place,
            PlaceTypes.Type type,
            PlaceNote note
    ) {}

    private record Candidate(
            JudgedPlace place,
            PlaceTypes.Type type,
            boolean excludedType
    ) {}

    public PartlyConfirmedPlaces(
            ConditionLevels levels,
            RerankerSupportCheck supports,
            OpposingEvidence opposing,
            PlaceTypes types,
            PlaceCardRepository cards,
            ObjectMapper mapper,
            @Value("${travelmate.conversation.partly-confirmed.enabled:false}") boolean enabled,
            @Value("${travelmate.conversation.partly-confirmed.timeout:5s}") Duration timeout
    ) {
        this.levels = levels;
        this.supports = supports;
        this.opposing = opposing;
        this.types = types;
        this.cards = cards;
        this.mapper = mapper;
        this.enabled = enabled;
        this.timeout = timeout;
    }

    @PreDestroy
    void shutdown() {
        calls.shutdownNow();
    }

    /** 근거를 확인하는 동안 조건을 나누도록 먼저 부른다. 끄거나 나눌 조건이 없으면 빈 값이다. */
    Optional<CompletableFuture<Split>> start(
            String message,
            List<JudgedPlace> judged
    ) {
        List<String> conditions = judged.stream().flatMap(place -> place.conditions().stream()).map(Condition::text).distinct().toList();
        return enabled && !conditions.isEmpty() ? called(() -> levels.execute(message, conditions)) : Optional.empty();
    }

    /**
     * 바로 돌아온다. 결과는 {@link #shown}으로 받는다.
     *
     * @param judged 1차 판정, 검색 순위대로. 부분은 여기서 고른 근거로 따로 확인한다
     * @param recommended 확인된 곳
     * @param hidden 앞에서 보여 줬거나 사용자가 뺀 장소
     * @param unusable 장소마다 근거로 쓰지 않을 문장을 찾는 규칙
     */
    Optional<CompletableFuture<List<Shown>>> execute(
            Optional<CompletableFuture<Split>> pending,
            List<JudgedPlace> judged,
            List<JudgedPlace> recommended,
            Collection<Long> hidden,
            Map<Long, Pattern> unusable
    ) {
        if (pending.isEmpty() || recommended.size() > MAX_CONFIRMED_PLACES) return Optional.empty();
        Set<Long> left = Stream.concat(hidden.stream(), recommended.stream().map(place -> place.place().placeId())).collect(Collectors.toSet());
        List<JudgedPlace> places = judged.stream().filter(place -> !left.contains(place.place().placeId())).toList();
        return called(() -> select(pending.get().join(), places, unusable));
    }

    /** 확인된 곳의 설명까지 끝난 뒤 부른다. 실패했거나 늦으면 빈 목록이다. */
    List<Shown> shown(Optional<CompletableFuture<List<Shown>>> pending) {
        if (pending.isEmpty()) return List.of();
        long started = System.nanoTime();
        try {
            List<Shown> shown = pending.get().join();
            record((System.nanoTime() - started) / 1_000_000.0, shown);
            return shown;
        } catch (RuntimeException exception) {
            log.warn("조건은 확인하지 못한 곳을 만들지 못함: {}", FailureCause.of(exception));
            return List.of();
        }
    }

    private <T> Optional<CompletableFuture<T>> called(Supplier<T> call) {
        var context = ObservationContext.capture();
        try {
            // 늦어도 이미 보낸 호출은 청구되므로 끊지 않고 끝까지 두어 실제 비용이 기록에 들어가게 한다.
            return Optional.of(CompletableFuture.supplyAsync(() -> {
                try (var scope = ObservationContext.open(context)) {
                    return call.get();
                }
            }, calls).orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS));
        } catch (RuntimeException exception) {
            log.warn("조건은 확인하지 못한 곳을 찾기 시작하지 못함: {}", FailureCause.of(exception));
            return Optional.empty();
        }
    }

    private List<Shown> select(
            Split split,
            List<JudgedPlace> places,
            Map<Long, Pattern> unusable
    ) {
        // 무엇을 놓쳤는지 확인할 근거가 없으므로 갈 수 있는 곳이라고 볼 수 없다.
        if (split.missesMust()) return List.of();
        Map<Long, PlaceCard> details = cards.findByIds(places.stream().map(place -> place.place().placeId()).toList());
        List<JudgedPlace> checked = supports.execute(places.stream().map(place -> inParts(place, split)).toList());
        Set<String> musts = parts(split).filter(part -> part.level() == Level.MUST).map(Part::text).collect(Collectors.toSet());
        Map<String, String> labels = parts(split).collect(Collectors.toMap(Part::text, Part::label, (first, second) -> first));
        List<Candidate> candidates = checked.stream()
                .map(place -> withoutDoubtedLabels(place, labels))
                .map(place -> candidate(place, split, details.get(place.place().placeId()), labels))
                .filter(candidate -> canShow(candidate, split, musts))
                .sorted(Comparator.comparingLong((Candidate candidate) -> confirmedPreferences(candidate.place(), musts)).reversed())
                .toList();
        return unopposed(candidates, unusable).stream()
                .map(candidate -> new Shown(candidate.place(), candidate.type(), note(candidate, labels))).toList();
    }

    private static Stream<Part> parts(Split split) {
        return split.parts().values().stream().flatMap(Collection::stream);
    }

    /** 1차 판정과 그 근거 문장을 부분마다 그대로 물려준다. 충족한 부분은 근거 확인을 따로 받는다. */
    private static JudgedPlace inParts(
            JudgedPlace place,
            Split split
    ) {
        return new JudgedPlace(
                place.place(),
                place.conditions().stream().flatMap(condition -> split.parts().get(condition.text()).stream()
                        .map(part -> new Condition(part.text(), condition.verdict(), condition.supports(), condition.opposes()))).toList(),
                place.inconvenience()
        );
    }

    /** 두 조건에서 같은 부분이 나오면 한쪽만 확인될 수 있다. 한 번이라도 못 찾은 이름표는 확인된 것으로 치지 않는다. */
    private static JudgedPlace withoutDoubtedLabels(
            JudgedPlace place,
            Map<String, String> labels
    ) {
        Set<String> doubted = unknownLabels(place, labels);
        return place.recheckedMet(condition ->
                doubted.contains(comparable(labels.get(condition.text()))) ? Condition.unknown(condition.text()) : condition);
    }

    private static Set<String> unknownLabels(
            JudgedPlace place,
            Map<String, String> labels
    ) {
        return texts(place, Verdict.NO_EVIDENCE).stream().map(labels::get).map(PartlyConfirmedPlaces::comparable).collect(Collectors.toSet());
    }

    /** 띄어쓰기와 문장부호만 다르면 같은 이름표로 본다. 뜻이 비슷한 말은 합치지 않는다. */
    private static String comparable(String label) {
        return NOT_LETTERS.matcher(label).replaceAll("");
    }

    /** 보여 줄 만큼만 앞에서부터 묻고, 반대되는 문장이 있어 빠진 자리는 다음 후보로 채운다. */
    private List<Candidate> unopposed(
            List<Candidate> candidates,
            Map<Long, Pattern> unusable
    ) {
        List<Candidate> kept = new ArrayList<>();
        int asked = 0;
        while (kept.size() < MAX_PLACES && asked < candidates.size()) {
            var next = candidates.subList(asked, Math.min(candidates.size(), asked + MAX_PLACES - kept.size()));
            asked += next.size();
            Set<Long> opposed = opposing.execute(next.stream().map(PartlyConfirmedPlaces::asked).toList(), unusable);
            next.stream().filter(candidate -> !opposed.contains(candidate.place().place().placeId())).forEach(kept::add);
        }
        return kept;
    }

    /** 부분이 모두 확인됐으면 묶인 조건을 통째로는 확인하지 못한 곳이므로 부분을 모두 묻는다. */
    private static OpposingEvidence.Asked asked(Candidate candidate) {
        JudgedPlace place = candidate.place();
        List<String> unknown = texts(place, Verdict.NO_EVIDENCE);
        return new OpposingEvidence.Asked(place.place().placeId(), place.place().name(), unknown.isEmpty() ? texts(place, Verdict.MET) : unknown);
    }

    private static List<String> texts(
            JudgedPlace place,
            Verdict verdict
    ) {
        return place.conditions().stream().filter(condition -> condition.verdict() == verdict).map(Condition::text).distinct().toList();
    }

    private Candidate candidate(
            JudgedPlace place,
            Split split,
            PlaceCard detail,
            Map<String, String> labels
    ) {
        String category = detail == null ? null : detail.sourceCategory();
        Set<String> unknown = unknownLabels(place, labels);
        return new Candidate(
                place,
                types.confirmed(split.placeTypes(), place.place().name(), category)
                        .filter(type -> !unknown.contains(comparable(type.name()))).orElse(null),
                types.confirmed(split.excludedPlaceTypes(), place.place().name(), category).isPresent()
        );
    }

    private static boolean canShow(
            Candidate candidate,
            Split split,
            Set<String> musts
    ) {
        JudgedPlace place = candidate.place();
        // 종류만 말했으면 확인하지 못한 조건이 없다.
        if (place.conditions().isEmpty() || candidate.excludedType() || place.has(Verdict.UNMET) || place.has(Verdict.CONFLICTING)) return false;
        if (place.conditions().stream().anyMatch(condition -> musts.contains(condition.text()) && condition.verdict() != Verdict.MET)) return false;
        if (!split.placeTypes().isEmpty()) return candidate.type() != null;
        long preferences = place.conditions().stream().filter(condition -> !musts.contains(condition.text())).count();
        return preferences >= MIN_PREFERENCES_WITHOUT_TYPE && confirmedPreferences(place, musts) > 0;
    }

    private static long confirmedPreferences(
            JudgedPlace place,
            Set<String> musts
    ) {
        return place.met().stream().filter(condition -> !musts.contains(condition.text())).count();
    }

    private static PlaceNote note(
            Candidate candidate,
            Map<String, String> labels
    ) {
        JudgedPlace place = candidate.place();
        Stream<String> type = Stream.ofNullable(candidate.type()).map(PlaceTypes.Type::name);
        Stream<String> confirmed = Stream.concat(type, texts(place, Verdict.MET).stream().map(labels::get));
        Stream<String> unknown = texts(place, Verdict.NO_EVIDENCE).stream().map(labels::get);
        // 리랭커에서 탈락한 문장은 조건에서 이미 지워져 인용되지 않는다.
        var quotes = RecommendationExplainer.quotedNotes(List.of(place)).get(0).lines().stream()
                .filter(quote -> quote.kind() != Kind.UNVERIFIED);
        return new PlaceNote(place.place().placeId(), Stream.of(
                line(Kind.CONFIRMED, "확인: ", confirmed),
                line(Kind.UNVERIFIED, "못 찾음: ", unknown),
                quotes
        ).flatMap(lines -> lines).toList());
    }

    private static Stream<PlaceNote.Line> line(
            Kind kind,
            String title,
            Stream<String> labels
    ) {
        Collection<String> distinct = labels
                .collect(Collectors.toMap(PartlyConfirmedPlaces::comparable, Function.identity(), (first, second) -> first, LinkedHashMap::new)).values();
        return distinct.isEmpty() ? Stream.empty() : Stream.of(new PlaceNote.Line(kind, title + String.join(", ", distinct), List.of()));
    }

    private void record(
            double waitedMs,
            List<Shown> shown
    ) {
        var event = mapper.createObjectNode().put("waitedMs", waitedMs);
        var places = event.putArray("places");
        shown.forEach(each -> places.addObject()
                .put("placeId", each.place().place().placeId())
                .put("type", each.type() == null ? null : each.type().id())
                .set("conditions", mapper.valueToTree(each.place().conditions().stream()
                        .map(condition -> Map.of("text", condition.text(), "verdict", condition.verdict())).toList())));
        ObservationContext.record(ObservationContext.Event.PARTLY_CONFIRMED, event);
    }
}
