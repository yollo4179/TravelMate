package com.yollo.TravelMate.domain.conversation.service;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import com.fasterxml.jackson.databind.JsonNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Citation;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;

/**
 * 리랭킹 상위 장소의 근거 원문을 문장으로 나누고 번호를 붙인다.
 * LLM은 번호만 고르고 인용문은 서버가 여기서 꺼내므로, 옮겨 적다가 원문과 달라지는 일이 없다.
 */
public record RecommendationEvidence(
        List<Place> places,
        Map<Integer, Sentence> sentences
) {
    static final int JUDGED_PLACES = 10;
    private static final String TOUR_API = "tourapi";
    /** 다녀온 사람이 글을 쓰는 곳. 공식 안내나 기사를 "후기"라고 부르지 않으려고 아는 곳만 적는다. */
    private static final Pattern REVIEW_SITE = Pattern.compile(
            "https?://([^/]+\\.)?((blog|map|place)\\.naver\\.com|tistory\\.com|brunch\\.co\\.kr|tripadvisor\\.[a-z.]+|trip\\.com|google\\.[a-z.]+)(/.*)?");

    public enum Kind {
        PLACE_DESCRIPTION("장소 설명"),
        VISITOR_REVIEW("후기"),
        WEB_TEXT("웹 글");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        private static Kind of(JsonNode document) {
            if (document.path("source_type").asText().equals(TOUR_API)) return PLACE_DESCRIPTION;
            return REVIEW_SITE.matcher(document.path("metadata").path("source_url").asText()).matches() ? VISITOR_REVIEW : WEB_TEXT;
        }
    }

    public record Sentence(
            int id,
            Kind kind,
            Citation citation
    ) {
        public String text() {
            return citation.quote();
        }
    }

    public record Place(
            long placeId,
            String name,
            List<Sentence> sentences
    ) {}

    /** @param unusable 장소마다 근거로 쓰지 않을 문장을 찾는 규칙 */
    static RecommendationEvidence of(
            ConversationTool.Result result,
            Map<Long, Pattern> unusable
    ) {
        return of(result, unusable, JUDGED_PLACES);
    }

    /** @param limit 앞에서부터 근거를 읽을 장소 수 */
    static RecommendationEvidence of(
            ConversationTool.Result result,
            Map<Long, Pattern> unusable,
            int limit
    ) {
        Map<Long, JsonNode> candidates = stream(result.modelData().path("candidates"))
                .collect(Collectors.toMap(candidate -> candidate.path("placeId").asLong(), Function.identity(), (first, second) -> first));
        List<Place> places = new ArrayList<>();
        int nextId = 1;
        for (JsonNode card : stream(result.publicData()).limit(limit).toList()) {
            long placeId = card.path("placeId").asLong();
            List<Sentence> numbered = new ArrayList<>();
            for (Sentence sentence : sentencesOf(placeId, candidates.get(placeId), result)) {
                if (unusable.containsKey(placeId) && unusable.get(placeId).matcher(sentence.text()).find()) continue;
                numbered.add(new Sentence(nextId++, sentence.kind(), sentence.citation()));
            }
            places.add(new Place(placeId, card.path("name").asText(), List.copyOf(numbered)));
        }
        return new RecommendationEvidence(
                List.copyOf(places),
                places.stream().map(Place::sentences).flatMap(Collection::stream)
                        .collect(Collectors.toUnmodifiableMap(Sentence::id, Function.identity()))
        );
    }

    /** 이 장소에 전달한 문장만 돌려준다. 하나라도 없는 번호이거나 다른 장소의 문장이면 빈 값이다. */
    Optional<List<Sentence>> resolve(
            long placeId,
            Collection<Integer> ids
    ) {
        List<Sentence> found = ids.stream().distinct().map(sentences::get)
                .filter(sentence -> sentence != null && sentence.citation().placeId() == placeId).toList();
        return found.size() == ids.stream().distinct().count() ? Optional.of(found) : Optional.empty();
    }

    boolean isEmpty() {
        return sentences.isEmpty();
    }

    /** 번호는 아직 없다. 장소에 귀속되지 않는 문장(다른 장소의 관계 근거 등)은 뺀다. */
    private static List<Sentence> sentencesOf(
            long placeId,
            JsonNode candidate,
            ConversationTool.Result result
    ) {
        if (candidate == null) return List.of();
        List<Sentence> found = new ArrayList<>();
        for (JsonNode evidence : candidate.path("selectedEvidence")) {
            String evidenceId = evidence.path("evidenceId").asText();
            var source = result.sources().get(evidenceId);
            if (source == null || source.placeId() != placeId) continue;
            JsonNode document = source.evidence().toJson();
            Kind kind = Kind.of(document);
            split(document.path("chunk_text").asText()).stream()
                    .map(sentence -> source.evidence().originalQuote(placeId, sentence))
                    .flatMap(Optional::stream)
                    .map(quote -> new Sentence(0, kind, new Citation(placeId, evidenceId, source.evidence().sourceId(), quote)))
                    .forEach(found::add);
        }
        return found;
    }

    static List<String> split(String text) {
        BreakIterator boundaries = BreakIterator.getSentenceInstance(Locale.KOREAN);
        boundaries.setText(text);
        List<String> parts = new ArrayList<>();
        int start = boundaries.first();
        for (int end = boundaries.next(); end != BreakIterator.DONE; start = end, end = boundaries.next()) {
            String sentence = text.substring(start, end).strip();
            if (sentence.codePoints().anyMatch(Character::isLetterOrDigit)) parts.add(sentence);
        }
        return List.copyOf(parts);
    }

    private static java.util.stream.Stream<JsonNode> stream(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }
}
