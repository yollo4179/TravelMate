package com.yollo.TravelMate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmProvider;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.ai.llm.budget.InputCountPolicy;
import com.yollo.TravelMate.ai.llm.budget.LlmCallGuard;
import com.yollo.TravelMate.ai.llm.budget.ProviderCreditException;
import com.yollo.TravelMate.ai.llm.budget.ProviderRejectedException;
import com.yollo.TravelMate.ai.llm.budget.TokenBudget;
import com.yollo.TravelMate.ai.llm.derived.OpenAiLlmClient;
import com.yollo.TravelMate.ai.llm.observation.ExecutionRecorder;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.RecommendationJobResponse;
import com.yollo.TravelMate.domain.conversation.repository.RecommendationJobRepository;
import com.yollo.TravelMate.domain.conversation.service.BodyCondition;
import com.yollo.TravelMate.domain.conversation.service.BodyGuide;
import com.yollo.TravelMate.domain.conversation.service.KakaoAnchorDetails;
import com.yollo.TravelMate.domain.conversation.service.RecommendationAnswer;
import com.yollo.TravelMate.domain.conversation.service.RecommendationFlows;
import com.yollo.TravelMate.domain.conversation.service.SearchOptions;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJobService;
import com.yollo.TravelMate.domain.conversation.service.RecommendationSearch;
import com.yollo.TravelMate.domain.place.location.LocationQueryParser;
import com.yollo.TravelMate.domain.place.location.LocationSearchRequest;
import com.yollo.TravelMate.domain.plan.data.response.PlanningResponse.JobStatus;

/** 크레딧 부족은 연결 실패나 속도 제한과 구분하고, 다시 부르지 않고, 까닭에 맞는 말로 알린다. */
@ExtendWith(OutputCaptureExtension.class)
class ProviderCreditTest {
    private static final String KEY = "test-key-not-for-logs";
    private static final String QUESTION = "무릎이 아픈데 갈 만한 곳";
    private static final String RESPONSES = "https://mock.invalid/v1/responses";
    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest
    @CsvSource({
            "429, insufficient_quota, insufficient_quota, true",
            "429, billing_error, credit_balance_exhausted, true",
            "429, tokens, rate_limit_exceeded, false",
            "500, server_error, unknown, false"
    })
    void onlyTheErrorCodeSeparatesMissingCreditFromOtherRefusals(
            int status,
            String type,
            String code,
            boolean credit,
            CapturedOutput output
    ) {
        String body = """
                {"error":{"message":"%s","type":"%s","code":"%s"}}""".formatted(QUESTION, type, code);
        for (boolean streaming : List.of(true, false)) {
            var failure = failure(HttpStatus.valueOf(status), MediaType.APPLICATION_JSON, body, streaming);
            assertThat(failure).isInstanceOf(ProviderRejectedException.class).hasMessageContaining("code=" + code);
            assertThat(failure instanceof ProviderCreditException).isEqualTo(credit);
        }
        assertThat(output.getAll().contains("LLM 크레딧 부족")).isEqualTo(credit);
        assertThat(output.getAll()).doesNotContain(KEY, QUESTION);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"type\":\"error\",\"code\":\"insufficient_quota\",\"message\":\"x\"} | true",
            "{\"type\":\"error\",\"error\":{\"type\":\"insufficient_quota\",\"message\":\"x\"}} | true",
            "{\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"insufficient_quota\"}}} | true",
            "{\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"server_error\"}}} | false"
    })
    void aStreamThatOpenedAndThenRanOutOfCreditIsAlsoTold(
            String event,
            boolean credit
    ) {
        var failure = failure(HttpStatus.OK, MediaType.TEXT_EVENT_STREAM, "data: " + event + "\n\n", true);
        assertThat(failure instanceof ProviderCreditException).isEqualTo(credit);
    }

    @Test
    void theLocationStepIsNotAskedTwice() {
        var llm = mock(LlmClient.class);
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenThrow(new ProviderCreditException("status=429"));
        var request = mock(LocationSearchRequest.class);
        when(request.message()).thenReturn(QUESTION);
        assertThat(catchThrowable(() -> new LocationQueryParser(llm, mapper, new DefaultResourceLoader(), true).execute(request)))
                .isInstanceOf(ProviderCreditException.class);
        verify(llm, times(1)).chat(anyList(), anyList(), any(StructuredOutput.class));
    }

    @Test
    void aJobThatStoppedAtTheLocationStepTellsTheSameLine(CapturedOutput output) {
        var jobs = mock(RecommendationJobRepository.class);
        var searches = mock(RecommendationSearch.class);
        when(jobs.insert(any(), anyString(), any(), anyString())).thenReturn(true);
        when(jobs.get(any(), anyString())).thenAnswer(call -> Optional.of(
                new RecommendationJobResponse(call.getArgument(0), JobStatus.QUEUED, "status", null, null, null)));
        when(searches.understand(any(), any(), any(), any())).thenThrow(new ProviderCreditException("status=429 code=insufficient_quota"));
        new RecommendationJobService(jobs, searches, new BodyCondition(null, mapper, null, false), new BodyGuide(null, mapper, null, false), mock(RecommendationAnswer.class), mock(RecommendationFlows.class), mock(SearchOptions.class), mock(KakaoAnchorDetails.class), mapper)
                .submit("owner", UUID.randomUUID(), new ConversationRequest(QUESTION, null, List.of()), QUESTION);
        verify(jobs, timeout(5000)).update(any(), eq(JobStatus.FAILED), isNull(), eq("지금은 추천을 할 수 없어. 잠시 뒤에 다시 물어봐 줘."));
        verify(searches, times(1)).understand(any(), any(), any(), any());
        assertThat(output.getAll()).contains("ProviderCreditException").doesNotContain(QUESTION);
    }

    /** 요청을 한 번만 받는 가짜 서버라 다시 부르면 실패한다. */
    private Throwable failure(
            HttpStatus status,
            MediaType contentType,
            String body,
            boolean streaming
    ) {
        var builder = RestClient.builder().baseUrl("https://mock.invalid/v1");
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(once(), requestTo(RESPONSES)).andRespond(withStatus(status).contentType(contentType).body(body));
        var limits = TokenBudget.Limits.builder().provider(LlmProvider.OPENAI).model("gpt-mock")
                .contextTokens(10_000).outputReservation(100).modelOutputLimit(100)
                .limitsModel("gpt-mock").limitsSource("MOCK model limits").build();
        var client = new OpenAiLlmClient(builder.build(), KEY, limits, new LlmCallGuard(mapper, mock(ExecutionRecorder.class)))
                .inputCountPolicy(InputCountPolicy.LOCAL_BOUND_FIRST).streaming(streaming);
        var failure = catchThrowable(() -> client.chat(List.of(LlmMessage.text(LlmMessage.Role.USER, QUESTION)), List.of()));
        server.verify();
        return failure;
    }
}
