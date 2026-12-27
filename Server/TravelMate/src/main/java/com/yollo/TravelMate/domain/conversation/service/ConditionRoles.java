package com.yollo.TravelMate.domain.conversation.service;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;

import lombok.RequiredArgsConstructor;

/** 1차 판정이 뽑은 조건마다 근거가 꼭 있어야 하는지 이름표를 붙인다. 조건을 새로 만들거나 다시 판정하지 않는다. */
@Component
@RequiredArgsConstructor
public class ConditionRoles {
    /** 사용자가 "A나 B"처럼 말했을 때만 하나로 충분하다고 본다. */
    private static final Pattern SAYS_OR = Pattern.compile("(?:나|거나|든가|든지)(?=[\\s,])|또는|혹은|아니면");
    /** 가는 거리는 서버가 검색에서 이미 적용하므로 말이 아니라 조건에 남은 것만 본다. */
    private static final Pattern LIMIT = Pattern.compile("(?:\\d+|[한두세네반몇]|서너|두세)\\s*(?:분|시간|km|킬로|미터)");
    private final LiliTurns lili;
    private final PlaceTypes types;
    private final ObjectMapper mapper;

    public enum Role {
        /** 종류만 말한 조건. 이름이나 분류로 확인한다. */
        PLACE_TYPE,
        /** 거기 가서 보거나 하려는 것. */
        PURPOSE,
        /** 틀리면 갈 수 없는 것. */
        BLOCKER,
        /** 나머지. 확인하지 못해도 된다. */
        MODIFIER
    }

    /** 틀리면 갈 수 없는 조건이라 LLM이 뭐라고 답하든 근거가 있어야 하는 말. */
    private enum Blocker {
        MOVING("휠체어|유모차|유아차|계단|경사|가파르|오르막|엘리베이터|장애인|거동|무릎|몸이?\\s*불편|초보"),
        PET("반려|애완|강아지|고양이|애견"),
        INDOOR("실내"),
        AGE("나이|연령|\\d+\\s*(?:세|살)|아이(?!스|디|돌)|어린이|아기(?!자기)|유아|어르신|노인|부모님|할머니|할아버지|임산부"),
        SAFETY("안전|위험"),
        COST("무료|공짜|입장료|요금|비용|가격|저렴|값싼|예산|(?<![가-힣])돈(?=\\s|을|이|도)"),
        HOURS("영업|운영|휴무|휴관|공휴일|요일에도|쉬는\\s*날|여는|열려|열린\\s*시간|문\\s*(?:을\\s*)?[열엶닫여]|늦게까지|밤늦|새벽"),
        ACCESS("예약|입장|출입|들어갈\\s*수|이용\\s*(?:할\\s*수|가능)|주차|화장실");

        private final Pattern words;

        Blocker(String words) {
            this.words = Pattern.compile(words);
        }

        boolean isIn(String text) {
            return words.matcher(text).find();
        }
    }

    /**
     * @param byCondition 조건 문구마다의 이름표
     * @param labels 확인하지 못했다고 말할 때 쓸 짧은 말
     * @param anyOf 하나만 맞으면 되는 조건들의 묶음. 묶이지 않은 조건은 들어 있지 않다
     * @param placeTypes 사용자가 직접 말한 장소 종류. 말하지 않았으면 비어 있다
     * @param excludedPlaceTypes 빼 달라고 한 장소 종류
     */
    public record Roles(
            Map<String, Role> byCondition,
            Map<String, String> labels,
            List<Set<String>> anyOf,
            List<String> placeTypes,
            List<String> excludedPlaceTypes
    ) {
        boolean hasPurpose() {
            return byCondition.containsValue(Role.PURPOSE);
        }
    }

    static boolean saysOr(String message) {
        return SAYS_OR.matcher(message).find();
    }

    /** 부르지 못했거나 답이 약속과 다르거나 뽑은 조건에서 못 가게 되는 조건이 빠졌으면 예외를 던진다. */
    Roles execute(
            String message,
            List<String> conditions
    ) {
        requireBlockersKept(message, conditions);
        List<String> spoken = types.spoken(types.words().keySet(), message);
        var input = mapper.createObjectNode().put("message", message);
        var numbered = input.putArray("conditions");
        IntStream.range(0, conditions.size()).forEach(index -> numbered.addObject().put("id", index + 1).put("text", conditions.get(index)));
        input.set("placeTypeTable", mapper.valueToTree(types.words().entrySet().stream().filter(entry -> spoken.contains(entry.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (first, second) -> first, LinkedHashMap::new))));
        JsonNode answer = lili.answer(
                LiliTurns.Stage.CONDITION_ROLES,
                LiliPrompts.Prompt.CONDITION_ROLES,
                new ConversationRequest("", null, List.of()),
                input,
                LiliTurnContract.CONDITION_ROLES_NAME,
                LiliTurnContract.conditionRolesSchema(conditions.size(), spoken)
        );
        return roles(message, conditions, answer);
    }

    private static void requireBlockersKept(
            String message,
            List<String> conditions
    ) {
        List<Blocker> lost = Arrays.stream(Blocker.values())
                .filter(blocker -> blocker.isIn(message) && conditions.stream().noneMatch(blocker::isIn)).toList();
        if (!lost.isEmpty()) throw new IllegalArgumentException("뽑은 조건에 못 가게 되는 조건이 빠졌습니다: " + lost);
    }

    private static Roles roles(
            String message,
            List<String> conditions,
            JsonNode answer
    ) {
        if (!answer.path("missedBlockers").isEmpty()) throw new IllegalArgumentException("뽑은 조건에 못 가게 되는 조건이 빠졌습니다.");
        Map<Integer, JsonNode> answers = StreamSupport.stream(answer.path("conditions").spliterator(), false)
                .collect(Collectors.toMap(condition -> condition.path("id").asInt(), condition -> condition));
        if (answers.size() != conditions.size()) throw new IllegalArgumentException("이름표를 받지 못한 조건이 있습니다.");
        List<String> placeTypes = texts(answer.path("placeTypes"));
        Map<String, Role> answered = IntStream.range(0, conditions.size()).boxed().collect(Collectors.toMap(conditions::get,
                index -> role(conditions.get(index), Role.valueOf(answers.get(index + 1).path("role").asText()), placeTypes)));
        Map<String, Role> byCondition = withOnlyWishAsPurpose(answered);
        return new Roles(
                byCondition,
                IntStream.range(0, conditions.size()).boxed().collect(Collectors.toMap(conditions::get, index -> answers.get(index + 1).path("label").asText().strip())),
                saysOr(message) ? anyOf(conditions, byCondition, answer.path("anyOf")) : List.of(),
                placeTypes,
                texts(answer.path("excludedPlaceTypes"))
        );
    }

    private static Role role(
            String condition,
            Role answered,
            Collection<String> placeTypes
    ) {
        if (LIMIT.matcher(condition).find() || Arrays.stream(Blocker.values()).anyMatch(blocker -> blocker.isIn(condition))) return Role.BLOCKER;
        // 말한 종류가 표에 없으면 이름이나 분류로 확인할 수 없으므로 근거를 찾는다.
        return answered == Role.PLACE_TYPE && placeTypes.isEmpty() ? Role.PURPOSE : answered;
    }

    /** 종류를 빼고 남은 바람이 하나뿐이면 그것이 핵심 목적이다. "조용한 공원"은 조용함이 확인돼야 한다. */
    private static Map<String, Role> withOnlyWishAsPurpose(Map<String, Role> roles) {
        boolean onlyOne = roles.values().stream().filter(role -> role != Role.PLACE_TYPE).count() == 1;
        if (!onlyOne) return roles;
        return roles.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                entry -> entry.getValue() == Role.MODIFIER ? Role.PURPOSE : entry.getValue()));
    }

    /** 이름표가 다른 조건을 묶으면 못 가게 되는 조건을 건너뛸 수 있어, 핵심 목적끼리와 못 가게 되는 조건끼리만 묶는다. */
    private static List<Set<String>> anyOf(
            List<String> conditions,
            Map<String, Role> roles,
            JsonNode groups
    ) {
        return StreamSupport.stream(groups.spliterator(), false)
                .map(group -> RecommendationJudge.ids(group.path("ids")).stream().map(id -> conditions.get(id - 1)).collect(Collectors.toSet()))
                .filter(group -> group.size() > 1)
                .filter(group -> List.of(Role.PURPOSE, Role.BLOCKER).stream().anyMatch(role -> group.stream().allMatch(condition -> roles.get(condition) == role)))
                .toList();
    }

    private static List<String> texts(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).distinct().toList();
    }
}
