package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.ai.rerank.base.RerankClient;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Citation;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Kind;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Place;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;

/** 검색 순위대로 장소 3, 2, 1이고 모두 "조용함"을 충족한다. 리랭커는 장소 2만 통과시킨다. */
class SupportCheckTest {
    /** 시험한 프롬프트. SUPPORT_CHECK_FINAL_TRIAL_REPORT.md에 적은 값이다. */
    private static final String TRIED_PROMPT_SHA256 = "c00dc9efcf999637ce87ab3ac28c691879360c4557d08aa327c004c406741922";
    private static final long PASSED_BY_RERANKER = 2;
    private static final String TIMEOUT = "300ms";
    private static final long TOO_LONG_MS = 1500;
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final RerankClient reranker = mock(RerankClient.class);
    private final List<JsonNode> events = new ArrayList<>();

    private enum Failure {
        CALL_FAILED {
            @Override
            LlmTurn answer() {
                throw new IllegalStateException("OpenAI 서버 호출에 실패했습니다.");
            }
        },
        NOT_JSON {
            @Override
            LlmTurn answer() {
                return LlmTurn.builder().content("모르겠어요").build();
            }
        },
        UNKNOWN_RATING {
            @Override
            LlmTurn answer() {
                return LlmTurn.builder().content(items(item(1, "아마 맞음"))).build();
            }
        },
        LEFT_OUT {
            @Override
            LlmTurn answer() {
                return LlmTurn.builder().content(items(item(1, "맞음"), item(3, "맞음"))).build();
            }
        },
        ANSWERED_TWICE {
            @Override
            LlmTurn answer() {
                return LlmTurn.builder().content(items(item(1, "맞음"), item(1, "맞음"), item(2, "맞음"), item(3, "맞음"))).build();
            }
        },
        TOO_LATE {
            @Override
            LlmTurn answer() throws InterruptedException {
                Thread.sleep(TOO_LONG_MS);
                return LlmTurn.builder().content(items(item(1, "맞음"), item(2, "맞음"), item(3, "맞음"))).build();
            }
        };

        abstract LlmTurn answer() throws InterruptedException;
    }

    @BeforeEach
    void rerankerPassesOnePlace() {
        when(reranker.<String>rerank(anyString(), anyList(), any())).thenAnswer(call -> call.<List<String>>getArgument(1).stream()
                .map(text -> new RerankClient.Scored<>(text, text.equals(text(PASSED_BY_RERANKER)) ? 0.5f : 0.001f)).toList());
    }

    @Test
    void theSecondJudgmentIsUsedUnlessTheSettingSaysOtherwise() {
        answers(items(item(1, "약함"), item(2, "틀림"), item(3, "맞음")));
        assertThat(confirmed()).containsExactly(3L);
        assertThat(recorded("method")).isEqualTo("SECOND_JUDGMENT");
        events.clear();
        clearInvocations(llm);
        assertThat(confirmed(SupportCheckMethod.RERANKER)).containsExactly(PASSED_BY_RERANKER);
        verify(llm, never()).chat(anyList(), anyList(), any(StructuredOutput.class));
        assertThat(recorded("method")).isEqualTo("RERANKER");
    }

    @Test
    void onlyCorrectPassesTheSecondJudgment() throws Exception {
        answers(items(item(1, "약함"), item(2, "틀림"), item(3, "맞음")));
        assertThat(confirmed(SupportCheckMethod.SECOND_JUDGMENT)).containsExactly(3L);

        ArgumentCaptor<List<LlmMessage>> messages = ArgumentCaptor.captor();
        ArgumentCaptor<StructuredOutput> output = ArgumentCaptor.captor();
        verify(llm).chat(messages.capture(), anyList(), output.capture());
        assertThat(messages.getValue()).extracting(LlmMessage::role).containsExactly(LlmMessage.Role.SYSTEM, LlmMessage.Role.USER);
        assertThat(messages.getValue().get(1).content()).as("장소 번호순으로 묻는다").isEqualTo("""
                {"conditions":[{"condition":"조용함","items":[{"number":1,"sentences":["장소1 글"]},\
                {"number":2,"sentences":["장소2 글"]},{"number":3,"sentences":["장소3 글"]}]}]}""");
        assertThat(output.getValue().name()).isEqualTo("second_judgment");
        assertThat(LiliPrompts.sha256(LiliPrompts.Prompt.SUPPORT_CHECK)).isEqualTo(TRIED_PROMPT_SHA256);
    }

    @Test
    void theSettingTurnsTheCheckOffAndTheFirstJudgmentStands() {
        assertThat(confirmed(SupportCheckMethod.NONE)).containsExactly(3L, 2L, 1L);
        verify(reranker, never()).rerank(anyString(), anyList(), any());
        assertThat(recorded("method")).isEqualTo("NONE");
    }

    @ParameterizedTest
    @EnumSource(Failure.class)
    void aFailedLateOrPartialSecondJudgmentConfirmsNothingAndLeavesTheRerankerAlone(Failure failure) {
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenAnswer(call -> failure.answer());
        assertThat(confirmed(SupportCheckMethod.SECOND_JUDGMENT)).isEmpty();
        verify(reranker, never()).rerank(anyString(), anyList(), any());
        assertThat(recorded("method")).isEqualTo("SECOND_JUDGMENT");
        assertThat(recorded("failureCause")).isNotBlank().isNotEqualTo("null");
    }

    private List<Long> confirmed(SupportCheckMethod method) {
        return confirmed("CONVERSATION_SUPPORT_CHECK=" + method, "CONVERSATION_SUPPORT_CHECK_TIMEOUT=" + TIMEOUT);
    }

    /** 앱의 application.properties를 그대로 읽어 만든 SupportCheck로 확인한다. */
    private List<Long> confirmed(String... settings) {
        List<Long> confirmed = new ArrayList<>();
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withInitializer(context -> context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
                .withPropertyValues(settings)
                .withBean(ObjectMapper.class, () -> mapper)
                .withBean(RerankClient.class, () -> reranker)
                .withBean(LiliTurns.class, () -> new LiliTurns(ConversationGenerationPipeline.defaults(llm), mapper))
                .withBean(RerankerSupportCheck.class)
                .withBean(SecondJudgmentSupportCheck.class)
                .withBean(NoSupportCheck.class)
                .withBean(SupportCheck.class)
                .run(context -> {
                    try (var scope = ObservationContext.open(ObservationContext.Context.builder()
                            .mode(ObservationContext.Mode.MOCK).phase(ObservationContext.Phase.REQUEST).sink(events::add).build())) {
                        context.getBean(SupportCheck.class).execute(places()).stream().flatMap(List::stream)
                                .filter(place -> place.has(Verdict.MET)).map(place -> place.place().placeId()).forEach(confirmed::add);
                    }
                });
        return confirmed;
    }

    private String recorded(String field) {
        return events.stream().filter(event -> event.path("event").asText().equals("SUPPORT_CHECK")).findFirst().orElseThrow()
                .path("payload").path(field).asText();
    }

    private void answers(String content) {
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenReturn(LlmTurn.builder().content(content).build());
    }

    private static List<JudgedPlace> places() {
        return IntStream.of(3, 2, 1).mapToObj(id -> {
            var sentence = new Sentence(id, Kind.VISITOR_REVIEW, new Citation((long) id, "e" + id, "s" + id, text(id)));
            return new JudgedPlace(new Place(id, "장소" + id, List.of(sentence)),
                    List.of(new Condition("조용함", Verdict.MET, List.of(sentence), List.of())), List.of());
        }).toList();
    }

    private static String text(long placeId) {
        return "장소" + placeId + " 글";
    }

    private static String items(String... items) {
        return "{\"items\":[" + String.join(",", items) + "]}";
    }

    private static String item(
            int number,
            String rating
    ) {
        return "{\"number\":%d,\"missing\":\"\",\"rating\":\"%s\"}".formatted(number, rating);
    }
}
