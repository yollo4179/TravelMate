package com.yollo.TravelMate.domain.conversation.service;

import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 앞 추천에 이어서 하는 말을 알아본다. 여기서 모르는 말은 모두 LLM이 읽는다.
 */
final class FollowUpWords {

    /** 추천한 곳을 가리키며 빼 달라는 말: "여기는 빼고", "거기 말고". 순번이나 이름으로 빼는 말은 LLM이 읽는다. */
    private static final Pattern DROP_SHOWN = Pattern.compile(
            "(여기|거기|이곳|그곳|이거|그거|이것|그것|이\\s*장소|그\\s*장소)(들)?\\s*(은|는|도)?\\s*(다|전부|모두)?\\s*(빼고|말고|제외하고)");
    /** 뺄 순번은 LLM이 읽는다. 여기서는 순번 말고 다른 조건이 있는지만 본다. */
    private static final Pattern DROP_POSITIONS = Pattern.compile(
            "((첫|두|세|네|다섯|\\d+)\\s*(번째|번)|마지막|맨\\s*(앞|뒤|위|아래))\\s*(거|것|곳|데|장소)?\\s*(은|는|도|이랑|랑|하고|와|과)?|빼고|빼|말고|제외하고|제외");
    private static final Pattern ELSEWHERE = Pattern.compile("(다른|딴)\\s*(데|곳|장소)");
    /** "더 넓은 곳"은 넓은 장소를 찾는 말이라 넣지 않는다. */
    private static final Pattern WIDER = Pattern.compile("(더|좀|조금)\\s*(더\\s*)?(넓게|멀리)|(범위|반경|거리)(를|을)?\\s*(더|좀|조금)?\\s*(넓혀|늘려)");
    /** "강남역 쪽은?"처럼 기준만 바꾸는 말에서 위치를 가리키는 말. */
    private static final Pattern NEAR = Pattern.compile("(?<=^|\\s)(근처|주변|인근|쪽)(에서|에는|에|은|는|도|으로|의)?(?=[\\s\\p{Punct}]|$)");
    private static final Pattern FILLER = Pattern.compile(
            "(음+|어+|아+|그럼|그러면|그리고|좀|조금|더|다시|또|다른|딴|데|곳|장소|거|걸|건|으로|로|에서|에|은|는|도|를|을|의|이|가"
                    + "|없어|없나|없을까|있어|있나|있을까|어때|어떨까|찾아|보여|추천|알려|해|봐|줘|줄래|주세요|부탁|요)*");
    private static final Pattern NOT_WORDS = Pattern.compile("[^\\p{L}\\p{N}]+");

    private FollowUpWords() {}

    static boolean dropsShown(String message) {
        return DROP_SHOWN.matcher(message).find();
    }

    static boolean asksElsewhere(String message) {
        return ELSEWHERE.matcher(message).find();
    }

    static boolean asksWider(String message) {
        return WIDER.matcher(message).find();
    }

    /** 이어서 하는 말을 뺀 나머지. 새로 말한 조건이 있으면 여기에 남는다. */
    static String rest(String message) {
        return Stream.of(DROP_SHOWN, WIDER).reduce(message, (text, words) -> words.matcher(text).replaceAll(" "), (left, right) -> right).strip();
    }

    /** 위치 이름을 뺀 말에 거리나 부탁하는 말만 있고 찾을 곳의 조건은 하나도 없는지. */
    static boolean saysNoCondition(String text) {
        return FILLER.matcher(NOT_WORDS.matcher(NEAR.matcher(AppliedConditions.RANGE.matcher(text).replaceAll(" ")).replaceAll(" ")).replaceAll("")).matches();
    }

    static boolean onlyDropsPositions(String message) {
        return saysNoCondition(DROP_POSITIONS.matcher(message).replaceAll(" "));
    }

    static String withoutNear(String text) {
        return NEAR.matcher(text).replaceAll(" ").strip().replaceAll("\\s+", " ");
    }
}
