package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Kind;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.plan.prompts.ContextPlanPromptFactory.CitationSource;

/** 장소 1은 소개와 후기 하나를, 장소 2는 소개만 검색에서 받았다. */
class JudgmentReviewsTest {
    private static final String BLOG = "https://blog.naver.com/visitor/1";
    private static final String NEWS = "https://news.example.com/1";
    private final ObjectMapper mapper = new ObjectMapper();
    private final PlaceSemanticSearchClient search = mock(PlaceSemanticSearchClient.class);

    @Test
    void theNearestScopeKeepsTheSearchResultAsItIsAndReadsNothingMore() {
        var result = result();

        assertThat(reviews(JudgmentReviewScope.NEAREST).execute(result, "바람")).isSameAs(result);
        verifyNoInteractions(search);
    }

    @Test
    void allReviewsAreAddedOnceWithTheirSourceAndWithoutClosedFacilities() {
        stored(Map.of(
                1L, List.of(review(1, "바람이 시원했다.", BLOG), review(1, "수영장이 좋았다.", BLOG), review(1, "야경이 예쁘다.", NEWS)),
                2L, List.of(review(2, "벤치가 많다.", BLOG))
        ));
        var result = result();

        var evidence = RecommendationEvidence.of(reviews(JudgmentReviewScope.ALL).execute(result, "바람"), Map.of(1L, Pattern.compile("수영장")));

        assertThat(evidence.places()).extracting(RecommendationEvidence.Place::placeId).containsExactly(1L, 2L);
        assertThat(evidence.places().get(0).sentences()).extracting(Sentence::text).containsExactly("공원 1이다.", "바람이 시원했다.", "야경이 예쁘다.");
        assertThat(evidence.places().get(0).sentences()).extracting(Sentence::kind).containsExactly(Kind.PLACE_DESCRIPTION, Kind.VISITOR_REVIEW, Kind.WEB_TEXT);
        assertThat(evidence.places().get(1).sentences()).extracting(Sentence::text).containsExactly("공원 2이다.", "벤치가 많다.");
        // 받은 검색 결과는 고치지 않는다.
        assertThat(result.modelData()).isEqualTo(result().modelData());
        assertThat(result.sources()).hasSize(3);
    }

    @Test
    void aPlaceNeverGetsMoreThanTheLimitCountingTheReviewItAlreadyHad() {
        var many = IntStream.rangeClosed(1, 12).mapToObj(number -> review(1, number == 1 ? "바람이 시원했다." : "후기 " + number + "번.", BLOG)).toList();
        stored(Map.of(1L, many));

        var evidence = RecommendationEvidence.of(reviews(JudgmentReviewScope.ALL).execute(result(), "바람"), Map.of());

        assertThat(evidence.places().get(0).sentences()).filteredOn(sentence -> sentence.kind() == Kind.VISITOR_REVIEW)
                .hasSize(AllStoredReviews.MAX_REVIEWS_PER_PLACE).last().extracting(Sentence::text).isEqualTo("후기 10번.");
    }

    @Test
    void whenReviewsCannotBeReadTheSearchEvidenceIsJudged() {
        when(search.placeReviews(anyString(), any(), anyInt())).thenThrow(new IllegalStateException("search down"));
        var result = result();

        assertThat(reviews(JudgmentReviewScope.ALL).execute(result, "바람")).isSameAs(result);
    }

    private void stored(Map<Long, List<SearchEvidenceChunk>> reviews) {
        when(search.placeReviews("바람", List.of(1L, 2L), AllStoredReviews.MAX_REVIEWS_PER_PLACE)).thenReturn(reviews);
    }

    private JudgmentReviews reviews(JudgmentReviewScope scope) {
        return new JudgmentReviews(List.of(new NearestReview(), new AllStoredReviews(search)), scope);
    }

    private ConversationTool.Result result() {
        var cards = mapper.createArrayNode();
        var modelData = mapper.createObjectNode();
        var candidates = modelData.putArray("candidates");
        Map<String, CitationSource> sources = new HashMap<>();
        for (long placeId : List.of(1L, 2L)) {
            cards.addObject().put("placeId", placeId).put("name", "공원 " + placeId);
            var evidence = candidates.addObject().put("placeId", placeId).putArray("selectedEvidence");
            evidence.addObject().put("evidenceId", "base-" + placeId);
            sources.put("base-" + placeId, new CitationSource(placeId, chunk(placeId, "tourapi", "공원 " + placeId + "이다.", "")));
        }
        ((com.fasterxml.jackson.databind.node.ArrayNode) candidates.get(0).path("selectedEvidence")).addObject().put("evidenceId", "review-1");
        sources.put("review-1", new CitationSource(1L, review(1, "바람이 시원했다.", BLOG)));
        return ConversationTool.Result.builder().type(ResultType.PLACES).publicData(cards).modelData(modelData).sources(sources).build();
    }

    private SearchEvidenceChunk review(
            long placeId,
            String text,
            String sourceUrl
    ) {
        return chunk(placeId, "web_excerpt", text, sourceUrl);
    }

    private SearchEvidenceChunk chunk(
            long placeId,
            String sourceType,
            String text,
            String sourceUrl
    ) {
        var document = mapper.createObjectNode().put("chunk_id", "c").put("context_version", "v").put("source_id", "s")
                .put("source_version", "1").put("source_type", sourceType).put("chunk_text", text);
        document.putObject("metadata").put("source_url", sourceUrl);
        document.putObject("source_span").put("start", 0).put("end", text.length()).put("unit", "unicode_codepoint");
        document.putArray("place_refs").addObject().put("place_id", placeId).put("role", "subject");
        return new SearchEvidenceChunk(document);
    }
}
