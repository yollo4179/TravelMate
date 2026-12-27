package com.yollo.TravelMate.domain.conversation.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.plan.prompts.ContextPlanPromptFactory.CitationSource;

import lombok.RequiredArgsConstructor;

/** 순위를 매길 때는 후기를 1개만 봐도, 판정할 때는 저장된 후기를 모두 본다. 순위가 끝난 뒤에 더하므로 순위는 바뀌지 않는다. */
@Component
@RequiredArgsConstructor
public class AllStoredReviews implements JudgmentReviewStrategy {
    static final int MAX_REVIEWS_PER_PLACE = 10;
    private static final String EVIDENCE = "selectedEvidence";
    private static final String EVIDENCE_ID = "evidenceId";
    private final PlaceSemanticSearchClient search;

    @Override
    public boolean supports(JudgmentReviewScope scope) {
        return scope == JudgmentReviewScope.ALL;
    }

    @Override
    public ConversationTool.Result execute(
            ConversationTool.Result result,
            String query
    ) {
        List<Long> judged = StreamSupport.stream(result.publicData().spliterator(), false)
                .limit(RecommendationEvidence.JUDGED_PLACES).map(card -> card.path("placeId").asLong()).toList();
        Map<Long, List<SearchEvidenceChunk>> reviews = search.placeReviews(query, judged, MAX_REVIEWS_PER_PLACE);
        JsonNode modelData = result.modelData().deepCopy();
        Map<String, CitationSource> sources = new HashMap<>(result.sources());
        modelData.path("candidates").forEach(candidate -> add(
                candidate.path("placeId").asLong(),
                candidate.path(EVIDENCE),
                reviews.getOrDefault(candidate.path("placeId").asLong(), List.of()),
                sources
        ));
        return ConversationTool.Result.builder().type(result.type()).publicData(result.publicData())
                .modelData(modelData).sources(sources).build();
    }

    private static void add(
            long placeId,
            JsonNode evidence,
            List<SearchEvidenceChunk> reviews,
            Map<String, CitationSource> sources
    ) {
        Set<String> given = StreamSupport.stream(evidence.spliterator(), false)
                .map(chosen -> sources.get(chosen.path(EVIDENCE_ID).asText())).filter(source -> source != null)
                .map(source -> text(source.evidence())).collect(Collectors.toSet());
        long alreadyGiven = reviews.stream().filter(review -> given.contains(text(review))).count();
        reviews.stream().filter(review -> !given.contains(text(review))).limit(MAX_REVIEWS_PER_PLACE - alreadyGiven).forEach(review -> {
            String evidenceId = "R" + placeId + "-" + sources.size();
            sources.put(evidenceId, new CitationSource(placeId, review));
            ((ArrayNode) evidence).addObject().put(EVIDENCE_ID, evidenceId);
        });
    }

    private static String text(SearchEvidenceChunk chunk) {
        return chunk.toJson().path("chunk_text").asText();
    }
}
