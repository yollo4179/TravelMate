package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.ai.llm.budget.ProviderCreditException;
import com.yollo.TravelMate.ai.rerank.base.RerankClient;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Termination;
import com.yollo.TravelMate.domain.conversation.data.DialogueCut;
import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.data.result.PlaceCoverage;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse;
import com.yollo.TravelMate.domain.place.location.LocationSearchStatus;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;
import com.yollo.TravelMate.domain.place.source.tourapi.classification.LclsSystemCodeLookup;
import com.yollo.TravelMate.domain.plan.prompts.ContextPlanPromptFactory.CitationSource;

/** 장소마다 문장이 둘이다. 장소 n의 문장 번호는 2n-1(장소 설명), 2n(후기). */
class RecommendationAnswerTest {
    private static final String TALK = "{\"text\":\"마음에 드는 데 있어?\",\"emotion\":\"HAPPY\"}";
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final PlaceCoverageService coverage = mock(PlaceCoverageService.class);
    private final List<String> sent = new ArrayList<>();
    private final List<ConversationTool.Result> shownFirst = new ArrayList<>();
    // 새 구역을 기다리지 않고 먼저 내보낸 답.
    private final List<ConversationResponse> confirmedFirst = new ArrayList<>();
    private CountDownLatch levelsReady = new CountDownLatch(0);
    // 리랭커가 조건과 관계없다고 볼 문장에 든 말.
    private String unrelated;
    private boolean walkableOnly;
    private boolean rerankerDown;
    private static final Duration CHECK_TIMEOUT = Duration.ofMillis(200);
    // 근거를 별도 LLM 호출로 확인하다가 겪을 실패. null이면 리랭커로 확인한다.
    private CheckFailure checkFailure;
    private static final String NO_CREDIT = "크레딧 없음";
    private static final String LEVELS = "{\"conditions\":[{\"id\":1,\"role\":\"WANTED\",\"parts\":[{\"said\":\"조용한\",\"basis\":\"WISH\",\"text\":\"조용함\",\"label\":\"조용한지\",\"ifNotMet\":\"아쉽다\",\"level\":\"PREFER\"}]}],"
            + "\"missedMusts\":[],\"placeTypes\":[\"PARK\"],\"excludedPlaceTypes\":[]}";
    // 조건을 나눈 답. null이면 "조건이 딱 확인되지는 않은 곳" 구역을 끈다.
    private String levels;
    // 조건에 이름표를 붙인 답. null이면 수식어를 넘기는 규칙을 끈다.
    private String roles;
    private String message = "조용한 공원 찾아줘";
    private final RetriedCalls calls = new RetriedCalls(Duration.ofSeconds(5));
    private LocationGuide location;
    private Map<Long, Pattern> unusable = Map.of();
    private String reviewSource = "https://blog.naver.com/visitor/1";

    @BeforeEach
    void coverageUnknown() {
        when(coverage.current()).thenReturn(PlaceCoverage.UNKNOWN);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            // supports, opposes, LLM의 답, 서버의 판정
            "1, -, MET, MET",
            "-, 2, UNMET, UNMET",
            "-, -, NO_EVIDENCE, NO_EVIDENCE",
            "1, 2, MET, CONFLICTING",        // 근거가 엇갈리면 LLM이 충족이라고 해도 엇갈림
            "1, 2, UNMET, CONFLICTING",
            "-, -, MET, NO_EVIDENCE",        // 근거 번호 없는 충족은 믿지 않는다
            "-, 2, MET, NO_EVIDENCE",
            "3, -, MET, NO_EVIDENCE",        // 다른 장소의 문장
            "99, -, MET, NO_EVIDENCE",       // 없는 번호
            "1, 99, MET, NO_EVIDENCE"        // 하나라도 없는 번호면 그 판정을 버린다
    })
    void theServerDecidesTheVerdictFromTheCitedSentences(
            String supports,
            String opposes,
            String answered,
            RecommendationJudge.Verdict expected
    ) throws Exception {
        var answer = judgment(place(1, supports, opposes, answered), place(2, "3", null, "MET"));
        var judged = RecommendationJudge.judged(mapper.readTree(answer), AppliedConditions.NONE, RecommendationEvidence.of(found(2), Map.of()), false);
        assertThat(judged.get(0).conditions().get(0).verdict()).isEqualTo(expected);
    }

    @Test
    void anUnknownPlaceOrAPlaceAnsweredTwiceIsNotTrusted() throws Exception {
        var answer = judgment(place(77, "1", null, "MET"), place(1, "1", null, "MET"), place(1, null, "2", "UNMET"));
        var judged = RecommendationJudge.judged(mapper.readTree(answer), AppliedConditions.NONE, RecommendationEvidence.of(found(2), Map.of()), false);
        assertThat(judged).extracting(entry -> entry.place().placeId()).containsExactly(1L, 2L);
        assertThat(judged).allMatch(entry -> entry.has(RecommendationJudge.Verdict.NO_EVIDENCE));
    }

    @Test
    void onlyConfirmedPlacesAreRecommendedInTheOriginalOrder() {
        var response = run(5,
                judgment(place(1, null, "2", "UNMET"), place(2, "3", null, "MET"), place(3, "5", null, "MET"),
                        place(4, "7", null, "MET"), place(5, "9", null, "MET")),
                explanation("{\"placeId\":2,\"kind\":\"REASON\",\"evidenceIds\":[3],\"text\":\"조용한 숲길이 있어요.\"}"));
        assertThat(placeIds(response)).containsExactly(2L, 3L, 4L);
        assertThat(shownFirst).hasSize(1);
        assertThat(shownFirst.get(0).publicData()).isEqualTo(response.data());
        assertThat(sent.get(1)).doesNotContain("장소1").doesNotContain("장소5").contains("장소2");
        assertThat(response.modelTurns()).isEqualTo(2);
        // LLM이 고른 번호의 원문을 서버가 붙인다.
        var reason = response.placeNotes().get(0).lines().get(0);
        assertThat(reason.text()).isEqualTo("조용한 숲길이 있어요.");
        assertThat(reason.citations()).extracting(ConversationResponse.Citation::quote).containsExactly("장소2 소개 문장이다.");
    }

    @Test
    void fewerThanThreeAreRecommendedWhenOthersDoNotMeetTheConditions() {
        var response = run(3,
                judgment(place(1, null, "2", "UNMET"), place(2, "3", null, "MET"), place(3, null, "6", "UNMET")),
                explanation(""));
        assertThat(placeIds(response)).containsExactly(2L);
    }

    @Test
    void nothingIsRecommendedOrExplainedWhenEveryPlaceIsUnmet() {
        var response = run(1, judgment(place(1, null, "2", "UNMET")));
        assertThat(response.items()).isEmpty();
        assertThat(shownFirst).isEmpty();
        assertThat(sent).hasSize(1);
        assertThat(response.message()).isEqualTo(LiliFixedLines.line(LiliFixedLines.Line.NO_PLACE_MEETS_CONDITIONS).text());
    }

    /** 조건이 "조용함", "넓음" 둘이다. 1은 근거 없음, 2는 엇갈림, 3은 하나만 충족, 4는 불충족, 5는 근거 없음. */
    @Test
    void whenNothingIsConfirmedTheUnconfirmedPlacesWaitForTheUserInOrderOfWhatIsKnown() {
        var response = run(5, """
                {"conditions":["조용함","넓음"],"places":[%s,%s,%s,%s,%s]}""".formatted(
                two(1, "[]", "[]", "NO_EVIDENCE"), two(2, "[3]", "[4]", "MET"), two(3, "[5]", "[]", "MET"),
                two(4, "[]", "[8]", "UNMET"), two(5, "[]", "[]", "NO_EVIDENCE")));

        assertThat(response.items()).isEmpty();
        assertThat(shownFirst).isEmpty();
        assertThat(sent).as("판정 말고는 LLM을 부르지 않는다").hasSize(1);
        assertThat(response.message()).isEqualTo("찾아본 곳 중에는 확인된 곳이 없어.");
        var waiting = response.unconfirmed();
        assertThat(waiting.items()).extracting(card -> card.path("placeId").asLong()).containsExactly(3L, 2L, 1L);
        assertThat(waiting.line()).isEqualTo(LiliFixedLines.line(LiliFixedLines.Line.UNCONFIRMED_SHOWN));
        assertThat(texts(waiting.placeNotes().get(0))).containsExactly(
                "REASON 장소 설명에 이렇게 나와 있어요: “장소3 소개 문장이다.”", "UNVERIFIED 확인하지 못했어요: 넓음");
        assertThat(texts(waiting.placeNotes().get(1))).containsExactly(
                "CAUTION 이 조건은 이야기가 엇갈려요: 조용함. 반대되는 말은 “장소2 다녀온 글이다.”", "UNVERIFIED 확인하지 못했어요: 넓음");
        assertThat(waiting.placeNotes().get(1).lines().get(0).citations()).hasSize(2);
        assertThat(texts(waiting.placeNotes().get(2))).containsExactly("UNVERIFIED 확인하지 못했어요: 조용함, 넓음");
    }

    /** 좁혀 찾았으면 1(충족한 조건이 없음)은 어느 구역에도 없고, 2(하나만 충족)는 못 찾았다는 말과 누리집을 지우지 않고 함께 보인다. */
    @Test
    void aNarrowedSearchShowsOnlyPlacesWithAReasonAndKeepsTheGuideWhenNothingIsConfirmed() {
        walkableOnly = true;
        levels = "{\"conditions\":[]}";
        var none = run(2, """
                {"conditions":["조용함","넓음"],"places":[%s,%s]}""".formatted(two(1, "[]", "[]", "NO_EVIDENCE"), two(2, "[3]", "[]", "MET")));

        assertThat(none.items()).isEmpty();
        assertThat(none.dialogue()).containsExactly(LiliFixedLines.line(LiliFixedLines.Line.NO_WALKABLE_PLACE));
        assertThat(none.accessGuide().url()).isEqualTo("https://access.visitkorea.or.kr");
        assertThat(none.unconfirmed().items()).extracting(card -> card.path("placeId").asLong()).containsExactly(2L);

        levels = LEVELS;
        var found = run(4, judgment(place(1, "1", null, "MET"), place(2, null, null, "NO_EVIDENCE"), place(3, null, "6", "UNMET"),
                place(4, null, null, "NO_EVIDENCE")), explanation(""));
        assertThat(placeIds(found)).containsExactly(1L);
        assertThat(found.accessGuide()).isNull();
        assertThat(found.partlyConfirmed()).as("분류만 확인된 곳은 인용할 글이 없다").isNull();
    }

    @Test
    void aMetVerdictWhoseSentencesDoNotSpeakOfTheConditionIsNotConfirmed() {
        unrelated = "장소1 소개";
        var response = run(2, judgment(place(1, "1", null, "MET"), place(2, "3", null, "MET")), explanation(""));
        assertThat(placeIds(response)).containsExactly(2L);
    }

    /** 근거에는 조건이 있지만 옮긴 문장에는 다른 장점만 있을 때. */
    @Test
    void aReasonThatLeavesOutTheConditionIsReplacedByTheOriginal() {
        unrelated = "박물관";
        var response = run(1, judgment(place(1, "2", null, "MET")),
                explanation("{\"placeId\":1,\"kind\":\"REASON\",\"evidenceIds\":[2],\"text\":\"박물관이 잘 꾸며져 있어요.\"}"));
        assertThat(lines(response, 0)).containsExactly("REASON 후기에 이렇게 나와 있어요: “장소1 다녀온 글이다.”");
    }

    @Test
    void theStrongestProofOfTheConditionComesFirst() {
        // 장소 설명(1)보다 후기(2)의 점수가 높다.
        var response = run(1, judgment(place(1, "1,2", null, "MET")), explanation("""
                {"placeId":1,"kind":"REASON","evidenceIds":[1],"text":"공원이에요."},
                {"placeId":1,"kind":"REASON","evidenceIds":[2],"text":"조용했다는 후기가 있어요."}"""));
        assertThat(lines(response, 0)).containsExactly("REASON 조용했다는 후기가 있어요.", "REASON 공원이에요.");
    }

    @Test
    void anArticleOrOfficialPageIsNotCalledAReview() {
        reviewSource = "https://mediahub.seoul.go.kr/archives/1";
        var response = run(1, judgment(place(1, "2", null, "MET")),
                explanation("{\"placeId\":1,\"kind\":\"REASON\",\"evidenceIds\":[2],\"text\":\"조용하다는 후기가 있어요.\"}"));
        assertThat(lines(response, 0)).containsExactly("REASON 웹 글에 이렇게 나와 있어요: “장소1 다녀온 글이다.”");
    }

    @Test
    void anUnusableSentenceIsNeverEvidence() {
        unusable = Map.of(1L, Pattern.compile("소개\\s*문장"));
        run(1, judgment(place(1, null, null, "NO_EVIDENCE")));
        assertThat(sent.get(0)).doesNotContain("장소1 소개 문장이다.").contains("장소1 다녀온 글이다.");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "3, 2000, 조용하다고 확인된 곳을 3곳 찾았어., -",
            "1, 2000, 1km 안에는 확인된 곳이 1곳뿐이야. 2km로 넓힐까?, 2000",
            "2, -, 1km 안에는 확인된 곳이 2곳뿐이야., -",
            "0, 2000, 1km 안에는 확인된 곳이 없어., 2000"
    })
    void theLineAndTheOfferToWidenFollowTheNumberOfConfirmedPlaces(
            int confirmed,
            Integer wider,
            String line,
            Integer offered
    ) {
        location = guide(wider);
        var places = IntStream.rangeClosed(1, 3)
                .mapToObj(id -> id <= confirmed ? place(id, String.valueOf(2 * id - 1), null, "MET") : place(id, null, null, "NO_EVIDENCE"))
                .toArray(String[]::new);
        var response = run(3, judgment(places), explanation(""));
        assertThat(response.message()).isEqualTo(line);
        assertThat(response.items()).hasSize(confirmed);
        assertThat(response.location().widerRadiusMeters()).isEqualTo(offered);
        assertThat(response.unconfirmed() != null).isEqualTo(confirmed == 0);
    }

    @ParameterizedTest
    @CsvSource({"조용한 곳, 조용하다고", "조용함, 조용하다고", "사람이 적은 곳, 사람이 적다고", "야경이 좋은 곳, 야경이 좋다고",
            "그늘이 있음, 그늘이 있다고", "주차 가능, 말한 조건이", "실내, 말한 조건이", "산책로를 포함, 말한 조건이"})
    void theConditionIsSaidBackOnlyWhenItsFormIsKnown(
            String condition,
            String said
    ) {
        var judged = judgment(place(1, "1", null, "MET"), place(2, "3", null, "MET"), place(3, "5", null, "MET")).replace("조용함", condition);
        assertThat(run(3, judged, explanation("")).message()).isEqualTo(said + " 확인된 곳을 3곳 찾았어.");
    }

    @Test
    void anInconvenienceIsToldInOneLineEvenWhenTheModelForgetsIt() {
        var judged = judgment(place(1, "1", null, "MET").replace("\"inconvenience\":[]", "\"inconvenience\":[2]"));
        var forgotten = run(1, judged, explanation("{\"placeId\":1,\"kind\":\"REASON\",\"evidenceIds\":[1],\"text\":\"조용해요.\"}"));
        assertThat(lines(forgotten, 0)).containsExactly("REASON 조용해요.", "CAUTION 후기에 이렇게 나와 있어요: “장소1 다녀온 글이다.”");
        var told = run(1, judged, explanation("""
                {"placeId":1,"kind":"REASON","evidenceIds":[1],"text":"조용해요."},
                {"placeId":1,"kind":"CAUTION","evidenceIds":[2],"text":"후기에서 붐빈다고 해요."}"""));
        assertThat(lines(told, 0)).containsExactly("REASON 조용해요.", "CAUTION 후기에서 붐빈다고 해요.");
    }

    @Test
    void aFactCitingAnotherPlacesSentenceIsDroppedAndTheOriginalIsQuotedInstead() {
        var response = run(2,
                judgment(place(1, "1", null, "MET"), place(2, "3", null, "MET")),
                explanation("{\"placeId\":1,\"kind\":\"REASON\",\"evidenceIds\":[3],\"text\":\"지어낸 말이에요.\"}"));
        assertThat(lines(response, 0)).containsExactly("REASON 장소 설명에 이렇게 나와 있어요: “장소1 소개 문장이다.”");
    }

    @Test
    void nothingIsRecommendedWhenTheJudgmentFails() {
        location = guide(2000);
        var broken = run(5, "{\"conditions\":[]}");
        assertThat(broken.items()).isEmpty();
        assertThat(broken.unconfirmed()).isNull();
        assertThat(broken.location().widerRadiusMeters()).isNull();
        assertThat(broken.message()).isEqualTo(LiliFixedLines.line(LiliFixedLines.Line.JUDGMENT_UNAVAILABLE).text());
        assertThat(broken.termination()).isEqualTo(Termination.INVALID_RESPONSE);
    }

    /** 1은 하나만 충족, 2와 3은 모두 충족, 4는 엇갈림. 리랭커를 부르면 예외가 나므로 돌아가지 않았음을 함께 본다. */
    @ParameterizedTest
    @EnumSource(CheckFailure.class)
    void whenTheSecondJudgmentFailsOnlyPlacesTheFirstOneFullyMetAreShownAsUncertain(CheckFailure failure) {
        checkFailure = failure;
        rerankerDown = true;
        levels = LEVELS;
        roles = "부르면 안 됨";
        String met = both(2, "[3]", "[]", "MET", "[4]", "[]", "MET");
        var response = run(4, quietAndWide(two(1, "[1]", "[]", "MET"), met, both(3, "[5]", "[]", "MET", "[6]", "[]", "MET"),
                both(4, "[7]", "[8]", "MET", "[7]", "[]", "MET")));
        assertThat(response.items()).isEmpty();
        assertThat(shownFirst).isEmpty();
        assertThat(response.partlyConfirmed().items()).extracting(card -> card.path("placeId").asLong()).containsExactly(2L, 3L);
        assertThat(texts(response.partlyConfirmed().placeNotes().get(0))).containsExactly(
                "UNCERTAIN 확실하지 않음: 조용함, 넓음", "UNCERTAIN 소개 글에 이렇게 나와 있어: “장소2 소개 문장이다.”");

        var none = run(1, quietAndWide(two(1, "[1]", "[]", "MET")));
        assertThat(none.partlyConfirmed()).isNull();
        assertThat(none.items()).isEmpty();
        assertThat(none.message()).isEqualTo("찾아본 곳 중에는 확인된 곳이 없어.");

        walkableOnly = true;
        var narrowed = run(2, quietAndWide(two(1, "[1]", "[]", "MET"), met));
        assertThat(narrowed.partlyConfirmed()).as("몸 상태를 말한 질문").isNull();
        assertThat(narrowed.dialogue()).containsExactly(LiliFixedLines.line(LiliFixedLines.Line.NO_WALKABLE_PLACE));
    }

    private static String quietAndWide(String... places) {
        return "{\"conditions\":[\"조용함\",\"넓음\"],\"places\":[" + String.join(",", places) + "]}";
    }

    private enum CheckFailure {
        CALL_FAILED {
            @Override
            String answer() {
                throw new IllegalStateException("OpenAI 서버 호출에 실패했습니다.");
            }
        },
        TOO_LATE {
            @Override
            String answer() throws InterruptedException {
                Thread.sleep(3 * CHECK_TIMEOUT.toMillis());
                return "{\"items\":[]}";
            }
        },
        BROKEN {
            @Override
            String answer() {
                return "모르겠어요";
            }
        },
        PARTIAL {
            @Override
            String answer() {
                return "{\"items\":[{\"number\":1,\"missing\":\"\",\"rating\":\"맞음\"}]}";
            }
        };

        abstract String answer() throws InterruptedException;
    }

    @Test
    void withoutCreditTheJudgmentIsNotAskedAgainAndTheUserIsToldToComeBackLater() {
        var response = run(5, NO_CREDIT);
        assertThat(response.termination()).isEqualTo(Termination.CREDIT_EXHAUSTED);
        assertThat(response.message()).isEqualTo("지금은 추천을 할 수 없어. 잠시 뒤에 다시 물어봐 줘.");
        assertThat(response.items()).isEmpty();
        assertThat(sent).hasSize(1);
    }

    // 판정까지 끝난 추천은 버리지 않는다. 설명만 원문 인용으로 바뀐다.
    @Test
    void creditThatEndsAtTheExplanationKeepsTheConfirmedPlaces() {
        var response = run(1, judgment(place(1, "1", null, "MET")), NO_CREDIT);
        assertThat(response.termination()).isEqualTo(Termination.CREDIT_EXHAUSTED);
        assertThat(placeIds(response)).containsExactly(1L);
        assertThat(lines(response, 0)).containsExactly("REASON 장소 설명에 이렇게 나와 있어요: “장소1 소개 문장이다.”");
        assertThat(sent).hasSize(2);
    }

    @Test
    void aBrokenExplanationStillTellsReasonsFromTheOriginals() {
        var response = run(1, judgment(place(1, "1", null, "MET")), "not json");
        assertThat(response.termination()).isEqualTo(Termination.INVALID_RESPONSE);
        assertThat(response.message()).isEqualTo("찾아본 곳 중에는 확인된 곳이 1곳뿐이야.");
        assertThat(lines(response, 0)).containsExactly("REASON 장소 설명에 이렇게 나와 있어요: “장소1 소개 문장이다.”");
    }

    // LLM이 거리를 조건으로 적고 틀렸다고 답해도, 코드가 확인한 거리 때문에 장소가 빠지거나 확인 못 했다고 나오면 안 된다.
    @Test
    void distanceAndAreaCheckedByTheCodeAreNeverJudged() {
        var applied = new AppliedConditions(List.of("창경궁에서 1km 안"), List.of("창경궁"));
        String judged = """
                {"conditions":["창경궁에서 1km 안","걷기 좋음"],"places":[
                 {"placeId":1,"judgments":[{"condition":1,"supports":[],"opposes":[2],"verdict":"UNMET"},
                                           {"condition":2,"supports":[1],"opposes":[],"verdict":"MET"}],"inconvenience":[]},
                 {"placeId":2,"judgments":[{"condition":1,"supports":[],"opposes":[],"verdict":"NO_EVIDENCE"},
                                           {"condition":2,"supports":[],"opposes":[],"verdict":"NO_EVIDENCE"}],"inconvenience":[]}]}""";
        var response = run(applied, 2, judged, explanation(""));

        assertThat(sent.get(0)).contains("\"appliedByServer\":[\"창경궁에서 1km 안\"]");
        assertThat(placeIds(response)).containsExactly(1L);
        assertThat(lines(response, 0)).containsExactly("REASON 장소 설명에 이렇게 나와 있어요: “장소1 소개 문장이다.”");
    }

    @ParameterizedTest
    @CsvSource({"창경궁 근처", "둘러볼 거리가 있음", "가볼 만한 곳"})
    void aRequestWithOnlyALocationShowsTheTopThreeWithoutAskingForProof(String filler) {
        var applied = new AppliedConditions(List.of("창경궁에서 1km 안"), List.of("창경궁"));
        String nothingFound = "{\"placeId\":%d,\"judgments\":[{\"condition\":1,\"supports\":[],\"opposes\":[],\"verdict\":\"NO_EVIDENCE\"}],\"inconvenience\":[]}";
        String judged = "{\"conditions\":[\"" + filler + "\"],\"places\":[" + IntStream.rangeClosed(1, 4)
                .mapToObj(nothingFound::formatted).collect(Collectors.joining(",")) + "]}";
        var response = run(applied, 4, judged);
        assertThat(placeIds(response)).containsExactly(1L, 2L, 3L);
        assertThat(response.placeNotes()).allMatch(note -> note.lines().isEmpty());
        assertThat(response.unconfirmed()).isNull();
        assertThat(response.message()).isEqualTo(LiliFixedLines.line(LiliFixedLines.Line.RECOMMENDATION_READY).text());
    }

    /** 1곳은 모두 확인, 2는 근거 없음, 3은 불충족, 4는 리랭커에서 탈락. 분류는 모두 공원이다. */
    @Test
    void theNewSectionIsAddedWithoutTouchingTheConfirmedPlacesAndIsLeftOutWhenItsCallIsBroken() {
        unrelated = "장소4";
        String[] answers = {judgment(place(1, "1", null, "MET"), place(2, null, null, "NO_EVIDENCE"), place(3, null, "6", "UNMET"),
                place(4, "7", null, "MET")), explanation("")};
        var off = run(4, answers);
        levels = LEVELS;
        var on = run(4, answers);
        levels = "{\"conditions\":[]}";
        var broken = run(4, answers);

        assertThat(on.partlyConfirmed().items()).extracting(card -> card.path("placeId").asLong()).containsExactly(2L, 4L);
        assertThat(texts(on.partlyConfirmed().placeNotes().get(1))).containsExactly("CONFIRMED 확인: 공원", "UNVERIFIED 못 찾음: 조용한지");
        assertThat(on.partlyConfirmed().line().text()).isEqualTo("딱 맞는지는 확실하지 않지만, 볼 만한 곳은 있어.");
        assertThat(on.toBuilder().partlyConfirmed(null).build()).isEqualTo(off);
        assertThat(broken).isEqualTo(off);
    }

    /** 확인된 곳이 있든 없든, 새 구역이 늦으면 그것만 빠진 답이 먼저 나가고 끝난 답과 나머지가 같다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"1, -, MET, '딱 맞는지는 확실하지 않지만, 볼 만한 곳은 있어.'", "-, 2, UNMET, -"})
    void theConfirmedAnswerIsSentFirstWhileTheNewSectionIsStillBeingMade(
            String supports,
            String opposes,
            String verdict,
            String line
    ) {
        String[] answers = {judgment(place(1, supports, opposes, verdict), place(2, null, null, "NO_EVIDENCE"), place(3, null, "6", "UNMET"),
                place(4, null, null, "NO_EVIDENCE")), explanation("")};
        levels = LEVELS;
        levelsReady = new CountDownLatch(1);
        var late = run(4, answers);
        var first = confirmedFirst.get(0);
        assertThat(late.toBuilder().partlyConfirmed(null).message(first.message()).emotion(first.emotion()).dialogue(first.dialogue()).build())
                .isEqualTo(first);
        if (line == null) {
            assertThat(first.message()).isEqualTo("찾아본 곳 중에는 확인된 곳이 없어.");
            assertThat(late.dialogue()).extracting(DialogueCut::text)
                    .containsExactly("딱 맞는지는 확실하지 않지만, 볼 만한 곳은 있어.");
            assertThat(late.partlyConfirmed().line()).isNull();
        } else {
            assertThat(late.message()).isEqualTo(first.message());
            assertThat(late.partlyConfirmed().line().text()).isEqualTo(line);
        }

        levels = "{\"conditions\":[]}";
        levelsReady = new CountDownLatch(1);
        var broken = run(4, answers);
        assertThat(broken).isEqualTo(confirmedFirst.get(0));

        levels = null;
        run(4, answers);
        assertThat(confirmedFirst).isEmpty();
    }

    private PlaceTypes types() {
        return new PlaceTypes(new LclsSystemCodeLookup(mapper), mapper, DecisionMethod.STAGED);
    }

    private static PlaceCardRepository placeCards() {
        var cards = mock(PlaceCardRepository.class);
        when(cards.findByIds(any())).thenAnswer(call -> call.<List<Long>>getArgument(0).stream()
                .collect(Collectors.toMap(Function.identity(), id -> new PlaceCard(id, "근린공원", null, null, null))));
        return cards;
    }

    /** 1은 모두 확인, 2는 수식어만 근거 없음, 3은 핵심 목적이 근거 없음, 4는 수식어에 반대 근거. */
    @Test
    void aPlaceWithOnlyAnUnprovenModifierFollowsTheConfirmedOnesAndSaysWhatWasNotChecked() {
        message = "꽃을 보면서 걷기 좋은 공원 찾아줘";
        String judged = """
                {"conditions":["꽃 보기","걷기 좋음"],"places":[%s,%s,%s,%s]}""".formatted(
                both(1, "[1]", "[]", "MET", "[2]", "[]", "MET"),
                both(2, "[3]", "[]", "MET", "[]", "[]", "NO_EVIDENCE"),
                both(3, "[]", "[]", "NO_EVIDENCE", "[5]", "[]", "MET"),
                both(4, "[7]", "[]", "MET", "[]", "[8]", "UNMET"));
        var off = run(4, judged, explanation(""));
        assertThat(placeIds(off)).containsExactly(1L);

        roles = """
                {"conditions":[{"id":1,"ifNotMet":"볼 것이 없다","role":"PURPOSE","label":"꽃을 볼 수 있는지"},
                 {"id":2,"ifNotMet":"아쉽다","role":"MODIFIER","label":"걷기 좋은지"}],
                 "anyOf":[],"missedBlockers":[],"placeTypes":["PARK"],"excludedPlaceTypes":[]}""";
        var on = run(4, judged, explanation(""));
        assertThat(placeIds(on)).containsExactly(1L, 2L);
        assertThat(shownFirst).as("모두 확인된 곳은 이름표를 기다리지 않는다").hasSize(2);
        assertThat(lines(on, 0)).isEqualTo(lines(off, 0));
        assertThat(lines(on, 1)).containsExactly("REASON 장소 설명에 이렇게 나와 있어요: “장소2 소개 문장이다.”", "UNVERIFIED 걷기 좋은지는 확인하지 못했어");
        assertThat(on.message()).isEqualTo("2곳 골라 봤어. 확인하지 못한 점은 카드에 적어 뒀어.");

        roles = "{\"conditions\":[]}";
        assertThat(run(4, judged, explanation(""))).as("이름표를 받지 못하면 모두 확인된 곳만").isEqualTo(off);
        walkableOnly = true;
        roles = "부르면 안 된다";
        assertThat(placeIds(run(4, judged, explanation("")))).as("몸 상태를 말한 질문에는 쓰지 않는다").containsExactly(1L);
    }

    private static String both(
            long id,
            String firstSupports,
            String firstOpposes,
            String first,
            String secondSupports,
            String secondOpposes,
            String second
    ) {
        return """
                {"placeId":%d,"judgments":[{"condition":1,"supports":%s,"opposes":%s,"verdict":"%s"},
                 {"condition":2,"supports":%s,"opposes":%s,"verdict":"%s"}],"inconvenience":[]}"""
                .formatted(id, firstSupports, firstOpposes, first, secondSupports, secondOpposes, second);
    }

    private PartlyConfirmedPlaces partlyConfirmed(
            LiliTurns lili,
            RerankerSupportCheck check
    ) {
        var types = types();
        var search = mock(PlaceSemanticSearchClient.class);
        when(search.placeTexts(any())).thenAnswer(call -> call.<Collection<Long>>getArgument(0).stream()
                .collect(Collectors.toMap(Function.identity(), id -> List.of("나무가 많다."))));
        return new PartlyConfirmedPlaces(
                new ConditionLevels(lili, types, mapper),
                check,
                new OpposingEvidence(lili, search, mapper),
                types,
                placeCards(),
                mapper,
                levels != null,
                checkFailure != null,
                Duration.ofSeconds(5)
        );
    }

    private ConversationResponse run(
            int places,
            String... answers
    ) {
        return run(AppliedConditions.NONE, places, answers);
    }

    private ConversationResponse run(
            AppliedConditions applied,
            int places,
            String... answers
    ) {
        sent.clear();
        shownFirst.clear();
        confirmedFirst.clear();
        var remaining = new ArrayList<>(List.of(answers));
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenAnswer(invocation -> {
            List<LlmMessage> messages = invocation.getArgument(0);
            if (invocation.<StructuredOutput>getArgument(2).name().equals(LiliTurnContract.CONDITION_LEVELS_NAME)) {
                levelsReady.await(2, TimeUnit.SECONDS);
                return LlmTurn.builder().content(levels).build();
            }
            if (invocation.<StructuredOutput>getArgument(2).name().equals(LiliTurnContract.CONDITION_ROLES_NAME)) {
                return LlmTurn.builder().content(roles).build();
            }
            if (invocation.<StructuredOutput>getArgument(2).name().equals(LiliTurnContract.OPPOSING_EVIDENCE_NAME)) {
                return LlmTurn.builder().content("{\"places\":[{\"placeId\":2,\"opposes\":[]},{\"placeId\":4,\"opposes\":[]}]}").build();
            }
            if (invocation.<StructuredOutput>getArgument(2).name().equals(LiliTurnContract.SUPPORT_CHECK_NAME)) {
                return LlmTurn.builder().content(checkFailure.answer()).build();
            }
            sent.add(messages.get(messages.size() - 1).content());
            String answer = remaining.remove(0);
            if (answer.equals(NO_CREDIT)) throw new ProviderCreditException("status=429");
            return LlmTurn.builder().content(answer).build();
        });
        var lili = new LiliTurns(ConversationGenerationPipeline.defaults(llm), mapper);
        var check = new RerankerSupportCheck(new FakeReranker(), 0.01);
        return new RecommendationAnswer(new JudgmentReviews(List.of(new NearestReview()), JudgmentReviewScope.NEAREST), new RecommendationJudge(lili, mapper), new SupportCheck(
                List.of(check, new SecondJudgmentSupportCheck(lili, mapper, CHECK_TIMEOUT)), checkFailure == null ? SupportCheckMethod.RERANKER : SupportCheckMethod.SECOND_JUDGMENT, mapper),
                new SkippedModifiers(new ConditionRoles(lili, types(), mapper), types(), placeCards(), calls, mapper, roles != null), partlyConfirmed(lili, check), new RecommendationExplainer(lili, check, mapper),
                new ConversationAnswerRenderer(mapper), coverage, mapper).execute(
                new ConversationRequest(message, null, List.of()),
                "조용한 곳",
                new RecommendationSearch.Found(new ConversationEvidencePreparation.Prepared(ConversationEvidencePreparation.State.READY,
                        ConversationTool.Name.SEARCH_PLACES, found(places)), location, walkableOnly, unusable),
                applied,
                List.of(),
                shownFirst::add,
                confirmed -> {
                    confirmedFirst.add(confirmed);
                    levelsReady.countDown();
                }
        );
    }

    /** 관계없다고 정한 문장은 문턱보다 낮은 점수를, 나머지는 후기에 더 높은 점수를 준다. */
    private final class FakeReranker implements RerankClient {
        @Override
        public <T> List<Scored<T>> rerank(
                String query,
                List<T> candidates,
                Function<T, String> textOf
        ) {
            if (rerankerDown) throw new IllegalStateException("reranker down");
            return candidates.stream().map(candidate -> new Scored<>(candidate, score(textOf.apply(candidate)))).toList();
        }

        private float score(String text) {
            if (unrelated != null && text.contains(unrelated)) return 0.009f;
            return text.contains("다녀온 글") ? 0.9f : 0.5f;
        }
    }

    private static LocationGuide guide(Integer wider) {
        return new LocationGuide(LocationSearchStatus.OK,
                new LocationSearchResponse.AppliedLocation(LocationType.NAMED_PLACE, "시험역", 1000, null),
                List.of(), wider, null);
    }

    private ConversationTool.Result found(int places) {
        var cards = mapper.createArrayNode();
        var modelData = mapper.createObjectNode();
        var candidates = modelData.putArray("candidates");
        Map<String, CitationSource> sources = new LinkedHashMap<>();
        for (int placeId = 1; placeId <= places; placeId++) {
            cards.addObject().put("placeId", placeId).put("name", "장소" + placeId).put("region", "서울").put("city", "종로");
            var evidence = candidates.addObject().put("placeId", placeId).put("name", "장소" + placeId).putArray("selectedEvidence");
            addEvidence(evidence, sources, placeId, "tourapi", "장소" + placeId + " 소개 문장이다.");
            addEvidence(evidence, sources, placeId, "web_excerpt", "장소" + placeId + " 다녀온 글이다.");
        }
        return ConversationTool.Result.builder().type(ResultType.PLACES).publicData(cards).modelData(modelData).sources(sources).build();
    }

    private void addEvidence(
            com.fasterxml.jackson.databind.node.ArrayNode evidence,
            Map<String, CitationSource> sources,
            int placeId,
            String sourceType,
            String text
    ) {
        String evidenceId = placeId + "-" + sourceType;
        evidence.addObject().put("evidenceId", evidenceId);
        var document = mapper.createObjectNode().put("chunk_id", "c").put("context_version", "v").put("source_id", "s-" + evidenceId)
                .put("source_version", "1").put("source_type", sourceType).put("chunk_text", text);
        document.putObject("metadata").put("source_url", reviewSource);
        document.putObject("source_span").put("start", 0).put("end", text.length()).put("unit", "unicode_codepoint");
        document.putArray("place_refs").addObject().put("place_id", placeId).put("role", "subject");
        sources.put(evidenceId, new CitationSource(placeId, new SearchEvidenceChunk(document)));
    }

    private static String judgment(String... places) {
        return "{\"conditions\":[\"조용함\"],\"places\":[" + String.join(",", places) + "]}";
    }

    private static String place(
            long placeId,
            String supports,
            String opposes,
            String verdict
    ) {
        return """
                {"placeId":%d,"judgments":[{"condition":1,"supports":[%s],"opposes":[%s],"verdict":"%s"}],"inconvenience":[]}"""
                .formatted(placeId, supports == null ? "" : supports, opposes == null ? "" : opposes, verdict);
    }

    /** 첫 조건만 주어진 대로 답하고 둘째 조건은 근거가 없다. */
    private static String two(
            long placeId,
            String supports,
            String opposes,
            String verdict
    ) {
        return """
                {"placeId":%d,"judgments":[{"condition":1,"supports":%s,"opposes":%s,"verdict":"%s"},
                 {"condition":2,"supports":[],"opposes":[],"verdict":"NO_EVIDENCE"}],"inconvenience":[]}"""
                .formatted(placeId, supports, opposes, verdict);
    }

    private static String explanation(String facts) {
        return "{\"facts\":[" + facts + "],\"talk\":" + TALK + "}";
    }

    private static List<Long> placeIds(ConversationResponse response) {
        return response.items().stream().map(card -> card.path("placeId").asLong()).toList();
    }

    private static List<String> lines(
            ConversationResponse response,
            int index
    ) {
        return texts(response.placeNotes().get(index));
    }

    private static List<String> texts(PlaceNote note) {
        return note.lines().stream().map(line -> line.kind() + " " + line.text()).toList();
    }
}
