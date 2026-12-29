package com.yollo.TravelMate.domain.conversation.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Citation;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote.Kind;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote.Line;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;

import lombok.RequiredArgsConstructor;

/**
 * 2단계: 판정에 쓴 문장만 주고 사실 문장을 받는다. LLM이 함께 쓰는 대화 한 문장(talk)은 쓰지 않고 정해진 대사로 답한다.
 * 확인하지 못한 조건과, LLM이 빠뜨린 이유·주의는 서버가 정해진 문장으로 채운다.
 */
@Component
@RequiredArgsConstructor
public class RecommendationExplainer {
    private final LiliTurns lili;
    private final RerankerSupportCheck check;
    private final ObjectMapper mapper;

    /** 사용자가 꼭 알아야 하는 근거. opposes 가운데 하나라도 인용한 주의 문장이 있어야 한다. */
    private record Notice(
            String condition,
            List<Sentence> supports,
            List<Sentence> opposes
    ) {
        boolean coveredBy(Line line) {
            return line.kind() == Kind.CAUTION && opposes.stream().map(Sentence::citation).anyMatch(line.citations()::contains);
        }
    }

    /** facts는 검색 상태, 실제 지역, 제외 결과처럼 서버가 확인한 실행 사실이다. */
    public List<PlaceNote> execute(
            ConversationRequest request,
            ObjectNode facts,
            List<JudgedPlace> places
    ) {
        var input = mapper.createObjectNode().put("message", request.message());
        input.setAll(facts);
        var views = input.putArray("places");
        places.forEach(place -> views.add(view(place)));
        JsonNode answer = lili.answer(LiliTurns.Stage.RECOMMENDATION, LiliPrompts.Prompt.RECOMMENDATION, request, input,
                LiliTurnContract.RECOMMENDATION_NAME, LiliTurnContract.recommendationSchema());
        var written = StreamSupport.stream(answer.path("facts").spliterator(), false).toList();
        // 근거는 맞아도 옮긴 문장이 조건 말고 다른 장점만 말하면 이유로 쓰지 않고 원문을 인용한다.
        var related = check.related(places, (place, condition) -> written.stream().filter(fact -> isReasonOf(place, fact)).map(fact -> fact.path("text").asText()).toList());
        return places.stream().map(place -> note(place, written.stream()
                .filter(fact -> !isReasonOf(place, fact) || place.met().stream()
                        .anyMatch(condition -> related.get(condition.text()).containsKey(fact.path("text").asText()))).toList())).toList();
    }

    private static boolean isReasonOf(
            JudgedPlace place,
            JsonNode fact
    ) {
        return fact.path("placeId").asLong() == place.place().placeId() && Kind.valueOf(fact.path("kind").asText()) == Kind.REASON;
    }

    /** 이유나 주의로 쓸 문장이 하나도 없으면 LLM에 맡길 일이 없다. */
    static boolean hasFacts(List<JudgedPlace> places) {
        return places.stream().anyMatch(place -> !supports(place, Verdict.MET).isEmpty() || !notices(place).isEmpty());
    }

    /** LLM 설명을 쓸 수 없을 때. 판정은 이미 끝났으므로 원문 인용만으로 이유와 주의를 알린다. */
    static List<PlaceNote> quotedNotes(List<JudgedPlace> places) {
        return places.stream().map(place -> note(place, List.of())).toList();
    }

    private static PlaceNote note(
            JudgedPlace place,
            List<JsonNode> written
    ) {
        List<Sentence> met = supports(place, Verdict.MET);
        List<Notice> notices = notices(place);
        var lines = new ArrayList<>(written.stream()
                .filter(fact -> fact.path("placeId").asLong() == place.place().placeId())
                .flatMap(fact -> line(fact, met, notices)).toList());
        if (!met.isEmpty() && lines.stream().noneMatch(line -> line.kind() == Kind.REASON)) lines.add(quoted(Kind.REASON, met.get(0)));
        notices.stream().filter(notice -> lines.stream().noneMatch(notice::coveredBy)).toList()
                .forEach(notice -> lines.add(fallback(notice)));
        unverified(place).forEach(lines::add);
        return new PlaceNote(place.place().placeId(), lines.stream()
                .sorted(Comparator.comparing(Line::kind).thenComparing(line -> closestSupport(line, met))).toList());
    }

    /** 사용자가 말한 조건을 가장 직접 말하는 근거가 첫 줄에 온다. */
    private static int closestSupport(
            Line line,
            List<Sentence> met
    ) {
        return line.citations().stream().mapToInt(citation -> met.stream().map(Sentence::citation).toList().indexOf(citation))
                .filter(index -> index >= 0).min().orElse(met.size());
    }

    /** 이유는 충족으로 판정한 문장만, 주의는 알려야 하는 문장만 인용할 수 있다. 다른 번호가 섞이면 그 문장을 버린다. */
    private static Stream<Line> line(
            JsonNode fact,
            List<Sentence> met,
            List<Notice> notices
    ) {
        var kind = Kind.valueOf(fact.path("kind").asText());
        List<Sentence> allowed = kind == Kind.REASON ? met
                : notices.stream().flatMap(notice -> Stream.concat(notice.supports().stream(), notice.opposes().stream())).toList();
        Set<Integer> ids = Set.copyOf(RecommendationJudge.ids(fact.path("evidenceIds")));
        var cited = allowed.stream().distinct().filter(sentence -> ids.contains(sentence.id())).toList();
        if (cited.isEmpty() || cited.size() != ids.size()) return Stream.empty();
        var line = new Line(kind, fact.path("text").asText().strip(), citations(cited));
        // 방문 후기가 아닌 글을 후기라고 옮긴 문장은 쓰지 않는다.
        if (line.text().contains(RecommendationEvidence.Kind.VISITOR_REVIEW.label())
                && cited.stream().noneMatch(sentence -> sentence.kind() == RecommendationEvidence.Kind.VISITOR_REVIEW)) return Stream.empty();
        // 맞다는 쪽만 옮긴 문장은 주의가 아니다.
        return kind == Kind.CAUTION && notices.stream().noneMatch(notice -> notice.coveredBy(line)) ? Stream.empty() : Stream.of(line);
    }

    private static List<Notice> notices(JudgedPlace place) {
        var conflicts = place.conditions().stream().filter(condition -> condition.verdict() == Verdict.CONFLICTING)
                .map(condition -> new Notice(condition.text(), condition.supports(), condition.opposes())).toList();
        // 엇갈림으로 이미 알리는 문장이면 같은 말을 두 번 하지 않는다.
        boolean alreadyTold = conflicts.stream().anyMatch(notice -> notice.opposes().containsAll(place.inconvenience()));
        if (place.inconvenience().isEmpty() || alreadyTold) return conflicts;
        return Stream.concat(conflicts.stream(), Stream.of(new Notice(null, List.of(), place.inconvenience()))).toList();
    }

    private static Line fallback(Notice notice) {
        if (notice.condition() == null) return quoted(Kind.CAUTION, notice.opposes().get(0));
        return new Line(
                Kind.CAUTION,
                "이 조건은 이야기가 엇갈려요: %s. 반대되는 말은 “%s”".formatted(notice.condition(), notice.opposes().get(0).text()),
                citations(Stream.concat(notice.supports().stream(), notice.opposes().stream()).distinct().toList())
        );
    }

    private static Line quoted(
            Kind kind,
            Sentence sentence
    ) {
        return new Line(kind, "%s에 이렇게 나와 있어요: “%s”".formatted(sentence.kind().label(), sentence.text()), citations(List.of(sentence)));
    }

    private static Stream<Line> unverified(JudgedPlace place) {
        String conditions = place.conditions().stream().filter(condition -> condition.verdict() == Verdict.NO_EVIDENCE)
                .map(RecommendationJudge.Condition::text).collect(Collectors.joining(", "));
        // 근거 문장이 없는 장소는 판정하지 않아 조건이 없다. 문장이 있는데 조건이 없으면 말한 것이 거리와 지역뿐이라 모두 확인한 것이다.
        if (place.conditions().isEmpty() && place.place().sentences().isEmpty()) return Stream.of(new Line(Kind.UNVERIFIED, "말한 조건에 맞는지는 확인하지 못했어요.", List.of()));
        return conditions.isEmpty() ? Stream.empty() : Stream.of(new Line(Kind.UNVERIFIED, "확인하지 못했어요: " + conditions, List.of()));
    }

    private ObjectNode view(JudgedPlace place) {
        var node = mapper.createObjectNode().put("placeId", place.place().placeId()).put("name", place.place().name());
        node.set("reasons", RecommendationJudge.sentences(mapper, supports(place, Verdict.MET)));
        var cautions = node.putArray("cautions");
        notices(place).forEach(notice -> {
            var caution = cautions.addObject().put("condition", notice.condition());
            caution.set("supports", RecommendationJudge.sentences(mapper, notice.supports()));
            caution.set("opposes", RecommendationJudge.sentences(mapper, notice.opposes()));
        });
        return node;
    }

    private static List<Sentence> supports(
            JudgedPlace place,
            Verdict verdict
    ) {
        return place.conditions().stream().filter(condition -> condition.verdict() == verdict)
                .map(RecommendationJudge.Condition::supports).flatMap(Collection::stream).distinct().toList();
    }

    private static List<Citation> citations(List<Sentence> sentences) {
        return sentences.stream().map(Sentence::citation).toList();
    }
}
