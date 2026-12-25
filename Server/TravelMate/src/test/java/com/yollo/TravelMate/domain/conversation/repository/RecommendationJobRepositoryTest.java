package com.yollo.TravelMate.domain.conversation.repository;

import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.RecommendationJobResponse;
import com.yollo.TravelMate.domain.plan.data.response.PlanningResponse.JobStatus;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** One payload column holds the cards first and the finished response later; the status says which one it is. */
class RecommendationJobRepositoryTest {
    private static final String CARDS = "{\"type\":\"PLACES\",\"items\":[{\"placeId\":188}]}";
    private final UUID jobId = UUID.randomUUID();

    @Test
    void whileLiliIsExplainingThePayloadIsTheCardPreview() throws Exception {
        var job = stored(JobStatus.RUNNING, CARDS);
        assertNull(job.result());
        assertEquals(188, job.preview().path("items").get(0).path("placeId").asInt());
    }

    @Test
    void aFinishedJobShowsOnlyItsResult() throws Exception {
        var job = stored(JobStatus.SUCCEEDED, "{\"type\":\"PLACES\",\"message\":\"찾았어!\"}");
        assertEquals("찾았어!", job.result().path("message").asText());
        assertNull(job.preview());
    }

    // The explanation can fail after the preview was written; the cards must not pass for a finished answer.
    @Test
    void aJobThatFailedAfterItsPreviewShowsNeither() throws Exception {
        var job = stored(JobStatus.FAILED, CARDS);
        assertNull(job.result());
        assertNull(job.preview());
    }

    private RecommendationJobResponse stored(
            JobStatus status,
            String payload
    ) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getObject("job_id", UUID.class)).thenReturn(jobId);
        when(row.getString("status")).thenReturn(status.name());
        when(row.getString("result_payload")).thenReturn(payload);
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(row, 0));
        });
        return new RecommendationJobRepository(jdbc, new ObjectMapper()).get(jobId, "owner").orElseThrow();
    }
}
