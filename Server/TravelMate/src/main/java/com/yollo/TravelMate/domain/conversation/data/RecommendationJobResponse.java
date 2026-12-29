package com.yollo.TravelMate.domain.conversation.data;

import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.databind.JsonNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.plan.data.response.PlanningResponse.JobStatus;

/**
 * result is the finished ConversationResponse (cards, citations and LiLi's cuts); null until the job SUCCEEDED.
 * preview is the searched cards alone while LiLi is still explaining them; the app shows them first because the
 * explanation takes as long again as the search.
 */
public record RecommendationJobResponse(
        UUID jobId,
        JobStatus status,
        String statusUrl,
        JsonNode result,
        JsonNode preview,
        String errorMessage
) {
    public static final String STATUS_PATH = "/api/v1/recommendation-jobs/";

    public static String statusUrl(UUID jobId) {
        return STATUS_PATH + jobId;
    }

    public RecommendationJobResponse withResult(JsonNode filled) {
        return new RecommendationJobResponse(jobId, status, statusUrl, filled, preview, errorMessage);
    }

    /**
     * The cards in the same shape as ConversationResponse.items. answer is the finished answer that only lacks
     * partlyConfirmed; null while LiLi is still explaining the cards.
     */
    public record Preview(
            ResultType type,
            List<JsonNode> items,
            LocationGuide location,
            ConversationResponse answer
    ) {}
}
