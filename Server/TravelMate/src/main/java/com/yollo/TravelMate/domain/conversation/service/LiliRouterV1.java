package com.yollo.TravelMate.domain.conversation.service;

import com.yollo.TravelMate.domain.conversation.data.ConversationStreamEvent;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.ReusableAnswer;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Termination;
import com.yollo.TravelMate.domain.conversation.data.LiliBranch;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationRoutingModule;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.conversation.pipeline.ModuleSelection;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * LiLi answers first without place evidence and decides the branch. Search and plans run as jobs afterwards,
 * so the chat line is never delayed by retrieval and unrelated places never reach a plain conversation.
 */
@Component
@RequiredArgsConstructor
public class LiliRouterV1 implements ConversationRoutingModule {
    private static final Logger log = LoggerFactory.getLogger(LiliRouterV1.class);
    private final LiliTurns lili;
    private final List<LiliBranchHandler> handlers;
    private final ConversationAnswerRenderer renderer;
    private final ObjectMapper mapper;
    private final PlaceCoverageService coverage;
    private final List<LiliDecisionGate> gates;
    private final SearchFollowUps followUps;
    private final RepeatedQuestions repeated;

    @Override
    public boolean supports(Version version) {
        return version == Version.LILI_ROUTER_V1;
    }

    @Override
    public ConversationResponse execute(Turn given) {
        var followUp = followUps.execute(given);
        if (followUp.decision() != null) return handler(followUp.decision()).execute(new LiliBranchHandler.Input(followUp.turn(), followUp.decision()));
        Turn turn = followUp.turn();
        var request = turn.request();
        // LiLi gets facts the server can check exactly, not the IDs themselves: she picks a branch and positions,
        // and the server resolves them.
        boolean jobIdProvided = PlanningJobReference.single(request.message()).isPresent();
        var input = mapper.createObjectNode().put("message", request.message())
                .put("intentHint", request.intentHint().name())
                .put("planningRequestProvided", request.planningRequest() != null)
                .put("jobIdProvided", jobIdProvided)
                .put("displayedResultCount", request.displayedResult() == null ? 0 : request.displayedResult().placeIds().size());
        input.set("searchContext", mapper.valueToTree(request.searchContext()));
        // What the place data holds, read from the data: without it LiLi offered areas and kinds of places it cannot search.
        var covered = coverage.current();
        if (covered.known()) input.set("searchCoverage", mapper.valueToTree(covered.facts()));
        ReusableAnswer reusable = repeated.answer(turn.userUid(), request, LiliPrompts.sha256(LiliPrompts.Prompt.ROUTER), input);
        long started = System.nanoTime();
        var known = reusable.find().map(content -> LlmTurn.builder().content(content).build());
        var knownDecision = known.flatMap(this::searchDecision);
        if (knownDecision.isPresent()) {
            lili.record(LiliTurns.Stage.ROUTER, LiliPrompts.Prompt.ROUTER, known.get(), elapsed(started));
            return routed(turn, knownDecision.get());
        }
        final LlmTurn completion;
        try {
            // 스트리밍 턴이면 LiLi의 첫 대사(JSON의 message)를 만들어지는 대로 화면에 보낸다. 최종 대사는 COMPLETE가 정한다.
            completion = lili.call(LiliPrompts.Prompt.ROUTER, request, input,
                    LiliTurnContract.ROUTER_NAME, LiliTurnContract.routerSchema(offered(jobIdProvided)),
                    turn.progress() == null ? null : new SearchLineFilter(delta -> turn.progress().accept(new ConversationStreamEvent(
                            ConversationStreamEvent.Type.ANSWER_DELTA, mapper.getNodeFactory().textNode(delta)))));
        } catch (RuntimeException exception) {
            log.warn("LiLi 첫 응답 실패: {}", FailureCause.of(exception));
            lili.record(LiliTurns.Stage.ROUTER, LiliPrompts.Prompt.ROUTER, null, elapsed(started));
            return renderer.liliFallback(null, LiliTurns.termination(exception), 1, List.of());
        }
        lili.record(LiliTurns.Stage.ROUTER, LiliPrompts.Prompt.ROUTER, completion, elapsed(started));
        final LiliTurns.Decision decision;
        try {
            decision = lili.decision(completion.content());
        } catch (Exception exception) {
            return renderer.liliFallback(null, Termination.INVALID_RESPONSE, 1, List.of());
        }
        // 다시 쓰는 것은 검색 문장뿐이다. 인사 같은 대화는 물을 때마다 새로 답한다.
        if (decision.branch() == LiliBranch.SEARCH_PLACES) reusable.save(completion.content());
        return routed(turn, decision);
    }

    private Optional<LiliTurns.Decision> searchDecision(LlmTurn known) {
        try {
            return Optional.of(lili.decision(known.content()));
        } catch (Exception exception) {
            return Optional.empty();
        }
    }

    private ConversationResponse routed(
            Turn turn,
            LiliTurns.Decision decision
    ) {
        var stopped = gates.stream().map(gate -> gate.stop(turn, decision)).flatMap(Optional::stream).toList();
        // Gates check disjoint facts (a region the data lacks, a district the app's range leaves out), so two stops
        // mean the checks overlap and the user would get an arbitrary one of two lines.
        if (stopped.size() > 1) throw new IllegalStateException("More than one LiLi gate stopped the turn");
        return stopped.isEmpty() ? handled(turn, decision) : stopped.get(0);
    }

    private ConversationResponse handled(
            Turn turn,
            LiliTurns.Decision decision
    ) {
        var followUp = followUps.excluding(turn, decision);
        return handler(followUp.decision()).execute(new LiliBranchHandler.Input(followUp.turn(), followUp.decision()));
    }

    private LiliBranchHandler handler(LiliTurns.Decision decision) {
        return ModuleSelection.requireOne(handlers, candidate -> candidate.supports(decision.branch()), "LiLi branch");
    }

    // Live core run: with no job ID in the message LiLi still picked the job lookup the prompt told her not to pick.
    private static List<LiliBranch> offered(boolean jobIdProvided) {
        return Arrays.stream(LiliBranch.values()).filter(branch -> jobIdProvided || !branch.requiresJobId()).toList();
    }

    private static double elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000.0;
    }
}
