package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.ReusableAnswer;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest.HistoryMessage;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest.HistoryRole;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchRequest.SearchArea;

class RepeatedQuestionsTest {

    private static final String QUESTION = "조용한 곳 추천해줘";
    private static final String ANSWER = "{\"search_query\":\"조용히 쉴 곳\"}";
    private static final Instant BEFORE_MIDNIGHT = Instant.parse("2026-12-27T14:59:59Z");

    private final ObjectMapper mapper = new ObjectMapper();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final Map<String, String> stored = new HashMap<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(any())).thenAnswer(call -> stored.get(call.<String>getArgument(0)));
        doAnswer(call -> {
            assertThat(call.<Duration>getArgument(2)).isEqualTo(Duration.ofHours(24));
            return stored.put(call.getArgument(0), call.getArgument(1));
        }).when(values).set(anyString(), anyString(), any(Duration.class));
        answer("a", request(QUESTION, List.of(), null), "prompt-1", "model-1", BEFORE_MIDNIGHT).save(ANSWER);
    }

    @Test
    void theSameQuestionGetsTheKeptAnswer() {
        assertThat(answer("a", request(QUESTION, List.of(), null), "prompt-1", "model-1", BEFORE_MIDNIGHT).find()).contains(ANSWER);
    }

    @Test
    void anyDifferenceIsAnotherQuestion() {
        var asked = request(QUESTION, List.of(), null);
        var history = List.of(new HistoryMessage(HistoryRole.USER, "안녕"));
        var filtered = new PlaceSearchContext(null, "종로", null, List.of(), null);
        assertThat(List.of(
                answer("b", asked, "prompt-1", "model-1", BEFORE_MIDNIGHT),
                answer("a", request("조용한 곳", List.of(), null), "prompt-1", "model-1", BEFORE_MIDNIGHT),
                answer("a", request(QUESTION, history, null), "prompt-1", "model-1", BEFORE_MIDNIGHT),
                answer("a", request(QUESTION, List.of(), filtered), "prompt-1", "model-1", BEFORE_MIDNIGHT),
                answer("a", asked.withLocation(new SearchLocation(null, null, null, 1000, null)), "prompt-1", "model-1", BEFORE_MIDNIGHT),
                answer("a", asked, "prompt-2", "model-1", BEFORE_MIDNIGHT),
                answer("a", asked, "prompt-1", "model-2", BEFORE_MIDNIGHT),
                // 한국에서는 이미 다음 날이다.
                answer("a", asked, "prompt-1", "model-1", BEFORE_MIDNIGHT.plusSeconds(1))
        )).allSatisfy(other -> assertThat(other.find()).isEmpty());
    }

    @Test
    void neitherTheQuestionNorThePositionIsInTheKey() throws Exception {
        assertThat(stored.keySet()).allSatisfy(key -> assertThat(key).matches("travel_mate:llm:repeated_question:[0-9a-f]{64}"));

        // 현재 좌표만 다르면 같은 질문이다. 좌표는 LLM에도 가지 않아 답이 달라지지 않는다.
        var here = mapper.readValue("{\"message\":\"%s\",\"location\":{\"current\":{\"latitude\":37.4711987,\"longitude\":127.1893123}}}".formatted(QUESTION),
                ConversationRequest.class);
        assertThat(here.location().currentPoint()).isNotNull();
        assertThat(answer("a", here, "prompt-1", "model-1", BEFORE_MIDNIGHT).find()).contains(ANSWER);
    }

    @Test
    void aQuestionWithAMapAreaIsNeverKept() {
        var area = new PlaceSearchContext(null, null, null, List.of(), mock(SearchArea.class));
        assertThat(answer("a", request(QUESTION, List.of(), area), "prompt-1", "model-1", BEFORE_MIDNIGHT)).isSameAs(ReusableAnswer.NONE);
    }

    @Test
    void aStoppedStoreDoesNotStopTheConversation() {
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("down"));
        var answer = answer("a", request(QUESTION, List.of(), null), "prompt-1", "model-1", BEFORE_MIDNIGHT);
        assertThat(answer.find()).isEmpty();
        answer.save(ANSWER);
    }

    private ReusableAnswer answer(
            String userUid,
            ConversationRequest request,
            String prompt,
            String model,
            Instant now
    ) {
        return new RepeatedQuestions(redis, mapper, model, Clock.fixed(now, ZoneId.of("Asia/Seoul")))
                .answer(userUid, request, prompt, mapper.createObjectNode().put("message", request.message()));
    }

    private static ConversationRequest request(
            String message,
            List<HistoryMessage> history,
            PlaceSearchContext filters
    ) {
        return new ConversationRequest(message, null, history, filters);
    }
}
