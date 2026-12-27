package com.yollo.TravelMate.domain.conversation.service;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;

import jakarta.annotation.PreDestroy;

/** 근거 묶음이 조건에 맞는지 별도 LLM 호출로 다시 묻고, "맞음"만 통과시킨다. 실패하거나 늦거나 일부만 답하면 예외를 던진다. */
@Component
public class SecondJudgmentSupportCheck implements SupportCheckStrategy {
    /** 근거만 보고 판단하도록 대화와 질문은 주지 않는다. */
    private static final ConversationRequest NO_CONVERSATION = new ConversationRequest("", null, List.of());
    /** 추천 작업은 둘까지 함께 돈다. 늦어서 버린 호출이 남아 있어도 다음 확인이 돌 자리를 둔다. */
    private static final int MAX_CALLS = 4;
    private static final long IDLE_SECONDS = 60;
    private final LiliTurns lili;
    private final ObjectMapper mapper;
    private final Duration timeout;
    private final ExecutorService calls = new ThreadPoolExecutor(0, MAX_CALLS, IDLE_SECONDS, TimeUnit.SECONDS, new SynchronousQueue<>());

    public enum Rating {
        CORRECT("맞음"),
        WEAK("약함"),
        WRONG("틀림");

        private final String label;

        Rating(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** 한 장소의 한 조건과 그 근거. */
    private record Asked(
            long placeId,
            Condition condition
    ) {}

    public SecondJudgmentSupportCheck(
            LiliTurns lili,
            ObjectMapper mapper,
            @Value("${travelmate.conversation.judgment.support-check-timeout:5s}") Duration timeout
    ) {
        this.lili = lili;
        this.mapper = mapper;
        this.timeout = timeout;
    }

    @PreDestroy
    void shutdown() {
        calls.shutdownNow();
    }

    @Override
    public boolean supports(SupportCheckMethod method) {
        return method == SupportCheckMethod.SECOND_JUDGMENT;
    }

    @Override
    public List<JudgedPlace> execute(List<JudgedPlace> places) {
        // 검색 순위대로 물으면 앞 단계의 판단이 드러나므로 장소 번호순으로 묻는다.
        List<Asked> asked = places.stream()
                .flatMap(place -> place.met().stream().map(condition -> new Asked(place.place().placeId(), condition)))
                .distinct()
                .sorted(Comparator.comparing(Asked::placeId).thenComparing(each -> each.condition().text()))
                .toList();
        if (asked.isEmpty()) return places;
        Set<Asked> confirmed = confirmed(asked, answer(input(asked)));
        return places.stream().map(place -> place.recheckedMet(condition ->
                confirmed.contains(new Asked(place.place().placeId(), condition)) ? condition : Condition.unknown(condition.text()))).toList();
    }

    /** 빠뜨리거나 두 번 답한 번호가 있으면 어느 답이 어느 근거의 것인지 믿을 수 없다. */
    private static Set<Asked> confirmed(
            List<Asked> asked,
            JsonNode answer
    ) {
        Map<Integer, List<String>> ratings = StreamSupport.stream(answer.path("items").spliterator(), false).collect(Collectors.groupingBy(
                item -> item.path("number").asInt(),
                Collectors.mapping(item -> item.path("rating").asText(), Collectors.toList())
        ));
        if (IntStream.rangeClosed(1, asked.size()).anyMatch(number -> ratings.getOrDefault(number, List.of()).size() != 1)) {
            throw new IllegalStateException("근거 확인이 물은 번호마다 한 번씩 답하지 않았습니다.");
        }
        return IntStream.range(0, asked.size())
                .filter(index -> List.of(Rating.CORRECT.label()).equals(ratings.get(index + 1)))
                .mapToObj(asked::get).collect(Collectors.toSet());
    }

    private ObjectNode input(List<Asked> asked) {
        var input = mapper.createObjectNode();
        var conditions = input.putArray("conditions");
        asked.stream().map(each -> each.condition().text()).distinct().forEach(text -> {
            var items = conditions.addObject().put("condition", text).putArray("items");
            IntStream.range(0, asked.size()).filter(index -> asked.get(index).condition().text().equals(text)).forEach(index ->
                    items.addObject().put("number", index + 1).set("sentences", mapper.valueToTree(
                            asked.get(index).condition().supports().stream().map(Sentence::text).toList())));
        });
        return input;
    }

    private JsonNode answer(ObjectNode input) {
        var context = ObservationContext.capture();
        var pending = calls.submit(() -> {
            try (var scope = ObservationContext.open(context)) {
                return lili.answer(LiliTurns.Stage.SUPPORT_CHECK, LiliPrompts.Prompt.SUPPORT_CHECK, NO_CONVERSATION, input,
                        LiliTurnContract.SUPPORT_CHECK_NAME, LiliTurnContract.supportCheckSchema());
            }
        });
        try {
            return pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            // 이미 보낸 호출은 청구되므로 끊지 않고 끝까지 두어 실제 비용이 하루 상한과 기록에 들어가게 한다.
            throw new IllegalStateException(exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException(exception.getCause());
        }
    }
}
