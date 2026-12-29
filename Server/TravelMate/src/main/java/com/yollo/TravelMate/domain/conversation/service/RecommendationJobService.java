package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.BodyHandling;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.conversation.data.RemainingWish;
import com.yollo.TravelMate.domain.conversation.data.RecommendationJobResponse;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousUse;
import com.yollo.TravelMate.domain.conversation.data.SearchMemory;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.repository.RecommendationJobRepository;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.plan.data.response.PlanningResponse.JobStatus;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Search with LiLi's query, judge the top places and explain the remaining ones, outside the chat turn. */
@Service
@RequiredArgsConstructor
public class RecommendationJobService {
    private static final Logger log = LoggerFactory.getLogger(RecommendationJobService.class);
    private static final int WORKERS = 2;
    private static final int QUEUE_CAPACITY = 10;
    private final RecommendationJobRepository jobs;
    private final RecommendationSearch searches;
    private final BodyCondition bodyCondition;
    private final BodyGuide bodyGuide;
    private final RecommendationAnswer answers;
    private final RecommendationFlows flows;
    private final SearchOptions options;
    private final KakaoAnchorDetails kakaoDetails;
    private final ObjectMapper mapper;
    private final ExecutorService executor = new ThreadPoolExecutor(
            WORKERS,
            WORKERS,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(QUEUE_CAPACITY)
    );

    @PostConstruct
    void recover() {
        jobs.failInterruptedJobs();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public ConversationTool.Result submit(
            String userUid,
            UUID turnKey,
            ConversationRequest request,
            String query
    ) {
        UUID jobId = UUID.randomUUID();
        var payload = mapper.createObjectNode().put("query", query).put("message", request.message());
        payload.set("searchContext", mapper.valueToTree(request.searchContext()));
        if (request.location() != null) {
            payload.put("selectedPlaceId", request.location().selectedPlaceId()).put("kakaoPlaceId", request.location().kakaoPlaceId());
        }
        if (!jobs.insert(jobId, userUid, turnKey, payload.toString())) {
            return result(jobs.findByTurn(userUid, turnKey).orElseThrow());
        }
        var context = ObservationContext.child(ObservationContext.Phase.RECOMMENDATION_GENERATION, jobId.toString(), null, null);
        long submitted = System.nanoTime();
        try {
            executor.submit(() -> {
                try (var scope = ObservationContext.open(context)) {
                    run(jobId, userUid, turnKey, request, query, submitted);
                }
            });
        } catch (RejectedExecutionException exception) {
            log.warn("추천 실패: jobId={}, 대기열이 가득 참", jobId);
            jobs.update(jobId, JobStatus.FAILED, null, "추천 요청이 많습니다. 잠시 후 다시 요청해 주세요.");
        }
        return result(jobs.get(jobId, userUid).orElseThrow());
    }

    public RecommendationJobResponse get(UUID jobId, String userUid) {
        var job = jobs.get(jobId, userUid).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return job.withResult(kakaoDetails.fill(job.result()));
    }

    private void run(
            UUID jobId,
            String userUid,
            UUID turnKey,
            ConversationRequest asked,
            String routedQuery,
            long submitted
    ) {
        try {
            jobs.update(jobId, JobStatus.RUNNING, null, null);
            long started = System.nanoTime();
            var previous = previous(userUid, asked);
            var handledBefore = previous == null ? BodyHandling.NONE : previous.bodyHandling();
            boolean narrowedBefore = handledBefore == BodyHandling.NARROWED;
            // 같은 질문을 되풀이하면 새로 말한 것이 없으므로 앞 추천과 똑같이 찾는다.
            boolean repeats = previous != null && asked.location().previous().use().saysNothingNew();
            var sameWish = new BodyCondition.Checked(narrowedBefore ? new RemainingWish(asked.message(), routedQuery) : null);
            var checking = repeats
                    ? CompletableFuture.completedFuture(sameWish)
                    : bodyCondition.start(asked, routedQuery, narrowedBefore);
            // 안내에서 몸 상태를 빼기로 했으면 새로 말하기 전까지 다시 묻지 않는다. 다시 물으면 안내로 되돌아가 맴돈다.
            boolean ignoresBody = handledBefore == BodyHandling.IGNORED
                    || handledBefore == BodyHandling.GUIDED && asked.location().previous().use() == PreviousUse.WITHOUT_BODY_CONDITION;
            var guiding = ignoresBody && repeats
                    ? CompletableFuture.completedFuture(Optional.<RemainingWish>empty())
                    : bodyGuide.start(asked, routedQuery);
            var understood = searches.understand(userUid, asked, routedQuery, previous);
            long understoodAt = System.nanoTime();
            // 확인하지 못하면 앞 추천처럼 찾아, 좁혀 찾던 대화에 근거 없는 곳이 섞이지 않게 한다.
            var rest = Optional.ofNullable(checked(jobId, checking, sameWish).rest());
            var guided = checked(jobId, guiding, Optional.<RemainingWish>empty());
            double bodyConditionWaitMs = elapsed(understoodAt);
            // 다닐 수 있는지는 코드가 확인하므로 몸 상태는 앞 대화에 남은 것까지 판정에 넘기지 않는다.
            var request = rest.map(wish -> asked.withoutHistory().withMessage(wish.message())).orElse(ignoresBody ? asked.withoutHistory() : asked);
            String query = rest.map(RemainingWish::query).orElse(routedQuery);
            var wanted = rest.map(wish -> RecommendationSearch.wanting(understood, wish.query())).orElse(understood);
            var shownBefore = shownBefore(asked, previous);
            if (guided.isPresent()) {
                jobs.remember(jobId, RecommendationSearch.wanting(understood, guided.get().query()), shownBefore, guided.get(), BodyHandling.GUIDED);
                jobs.update(jobId, JobStatus.SUCCEEDED, mapper.writeValueAsString(answers.bodyGuide()), null);
                return;
            }
            var handling = rest.isPresent() ? BodyHandling.NARROWED : ignoresBody ? BodyHandling.IGNORED : BodyHandling.NONE;
            jobs.remember(jobId, wanted, shownBefore, rest.orElse(null), handling);
            var sameAnswer = sameAnswer(userUid, request, previous);
            if (sameAnswer.isPresent()) {
                jobs.update(jobId, JobStatus.SUCCEEDED, sameAnswer.get().toString(), null);
                return;
            }
            var pressed = options.pressed(userUid, asked);
            var searching = pressed.map(each -> asked.withExcludedPlaces(options.skipped(each.option()))).orElse(asked);
            var searched = searches.execute(userUid, turnKey, searching, query, wanted, rest.isPresent());
            var found = pressed.map(each -> SearchOptions.applied(searched, each.option())).orElse(searched);
            var prepared = found.prepared();
            var event = mapper.createObjectNode().put("state", prepared.state().name()).put("query", query)
                    .put("walkableOnly", found.walkableOnly()).put("bodyConditionWaitMs", bodyConditionWaitMs)
                    .put("sourceTool", prepared.source() == null ? null : prepared.source().wireName())
                    .put("queuedMs", (started - submitted) / 1_000_000.0)
                    .put("durationMs", elapsed(started));
            if (found.location() != null) {
                var applied = found.location().applied();
                event.put("locationStatus", found.location().status().name())
                        .put("locationType", applied == null ? null : applied.type().name())
                        .put("radiusMeters", applied == null ? null : applied.radiusMeters());
            }
            if (prepared.result() != null) {
                event.set("modelData", prepared.result().modelData());
                event.set("publicData", prepared.result().publicData());
            }
            ObservationContext.record(ObservationContext.Event.EVIDENCE_PREPARATION, event);
            var answered = answer(jobId, request, query, found, ignoresBody, shownBefore);
            if (flows.offersNextSearches()) answered = options.execute(request, wanted, found, answered, pressed.orElse(null));
            jobs.update(jobId, JobStatus.SUCCEEDED, mapper.writeValueAsString(answered), null);
        } catch (Exception exception) {
            log.warn("추천 실패: jobId={}, 원인={}", jobId, FailureCause.of(exception));
            jobs.update(jobId, JobStatus.FAILED, null, ConversationAnswerRenderer.stoppedLine(LiliTurns.termination(exception))
                    .map(line -> LiliFixedLines.line(line).text())
                    .orElse("추천 결과를 만들지 못했습니다."));
        }
    }

    private static <T> T checked(
            UUID jobId,
            CompletableFuture<T> checking,
            T fallback
    ) {
        try {
            return checking.join();
        } catch (CompletionException exception) {
            log.warn("몸 상태를 말했는지 확인하지 못함: jobId={}, 원인={}", jobId, FailureCause.of(exception));
            return fallback;
        }
    }

    /** 앞에서 보여 준 장소. "조건이 딱 확인되지는 않은 곳"에 같은 곳을 또 넣지 않으려고 이어 간다. */
    private static List<Long> shownBefore(
            ConversationRequest request,
            SearchMemory previous
    ) {
        return Stream.concat(
                previous == null ? Stream.empty() : previous.shownPlaceIds().stream(),
                request.displayedResult() == null ? Stream.empty() : request.displayedResult().placeIds().stream()
        ).distinct().toList();
    }

    private SearchMemory previous(
            String userUid,
            ConversationRequest request
    ) {
        if (request.location() == null || request.location().previous() == null) return null;
        return jobs.findMemory(request.location().previous().jobId(), userUid).orElse(null);
    }

    /**
     * 확인된 곳이 없던 검색을 바뀐 조건 없이 다시 물으면 앞 답을 그대로 쓴다. 다시 판정하면 LLM의 답이 흔들려 방금 없다던 곳을 추천할 수 있다.
     * 현재 위치에서 찾은 것은 사용자가 그새 움직였을 수 있어 다시 찾는다.
     */
    private Optional<JsonNode> sameAnswer(
            String userUid,
            ConversationRequest request,
            SearchMemory previous
    ) {
        if (previous == null || previous.wanted() == null) return Optional.empty();
        var location = request.location();
        boolean unchanged = location.previous().use() == PreviousUse.REPEAT && location.radiusMeters() == null
                && Objects.equals(location.kakaoPlaceId(), previous.kakaoPlaceId())
                && Objects.equals(location.selectedPlaceId(), previous.selectedPlaceId())
                && Objects.equals(request.searchContext(), previous.searchContext());
        if (!unchanged || previous.wanted().location().type() == LocationType.CURRENT_LOCATION) return Optional.empty();
        return jobs.get(location.previous().jobId(), userUid).map(RecommendationJobResponse::result)
                .filter(result -> result.path("unconfirmed").isObject());
    }

    private ConversationResponse answer(
            UUID jobId,
            ConversationRequest request,
            String query,
            RecommendationSearch.Found found,
            boolean ignoresBody,
            List<Long> shownBefore
    ) {
        if (found.location() != null && !found.location().hasPlaces()) return answers.withoutPlaces(found.location(), found.walkableOnly());
        UnaryOperator<ConversationResponse> noticed = ignoresBody ? RecommendationJobService::withoutBodyCondition : UnaryOperator.identity();
        return noticed.apply(flows.selected().execute(
                request,
                query,
                found,
                AppliedConditions.of(request.searchContext(), found.location()),
                shownBefore,
                selected -> preview(jobId, selected, found.location()),
                confirmed -> preview(jobId, noticed.apply(confirmed))
        ));
    }

    /** 앱은 새 구역이 준비되면 마지막 대사를 바꾸므로 앞에 붙인다. */
    private static ConversationResponse withoutBodyCondition(ConversationResponse answered) {
        var notice = LiliFixedLines.line(LiliFixedLines.Line.BODY_CONDITION_IGNORED);
        return answered.toBuilder().message(notice.text()).emotion(notice.emotion())
                .dialogue(Stream.concat(Stream.of(notice), answered.dialogue().stream()).toList()).build();
    }

    // 판정을 통과한 장소는 정해졌고 설명은 말만 더하므로, 카드는 설명을 기다리지 않는다.
    private void preview(
            UUID jobId,
            ConversationTool.Result found,
            LocationGuide location
    ) {
        if (found == null) return;
        var cards = ConversationResponse.itemsOf(found.type(), found.publicData());
        if (cards.isEmpty()) return;
        store(jobId, new RecommendationJobResponse.Preview(found.type(), cards, location, null));
    }

    private void preview(
            UUID jobId,
            ConversationResponse confirmed
    ) {
        store(jobId, new RecommendationJobResponse.Preview(confirmed.type(), confirmed.items(), confirmed.location(), confirmed));
    }

    private void store(
            UUID jobId,
            RecommendationJobResponse.Preview preview
    ) {
        jobs.preview(jobId, mapper.valueToTree(preview).toString());
    }

    private ConversationTool.Result result(RecommendationJobResponse job) {
        var data = mapper.createObjectNode().put("jobId", job.jobId().toString()).put("status", job.status().name())
                .put("statusUrl", job.statusUrl());
        return ConversationTool.Result.builder().type(ResultType.RECOMMENDATION_JOB).publicData(data).modelData(data).build();
    }

    private static double elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000.0;
    }
}
