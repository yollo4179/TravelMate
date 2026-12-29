package com.yollo.TravelMate.domain.conversation.service;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.domain.conversation.data.CharacterEmotion;
import com.yollo.TravelMate.domain.conversation.data.ConversationIntent;
import com.yollo.TravelMate.domain.conversation.data.DialogueCut;
import com.yollo.TravelMate.domain.conversation.data.DisplayedResult;
import com.yollo.TravelMate.domain.conversation.data.LiliBranch;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote;
import com.yollo.TravelMate.domain.conversation.tool.ToolSchemas;
import com.yollo.TravelMate.domain.place.data.internal.Sido;

/**
 * Strict schemas for LiLi's turns. Property order is generation order, so decisions come before the line
 * that has to agree with them, and cited sentence IDs come before the text that relies on them.
 */
public final class LiliTurnContract {
    public static final String ROUTER_NAME = "lili_router_v1";
    public static final String REPLY_NAME = "lili_reply_v1";
    public static final String JUDGMENT_NAME = "recommendation_judgment_v1";
    public static final String DECISION_NAME = "recommendation_decision_v1";
    public static final String DECISION_CONDITIONS_NAME = "decision_conditions_v1";
    public static final String DECISION_GRADES_NAME = "decision_grades_v1";
    public static final String BODY_GUIDE_NAME = "body_condition_v2";
    public static final String BODY_CONDITION_NAME = "body_condition_v4";
    /** 시험한 방법과 같은 요청이 되도록 시험 때의 이름을 그대로 쓴다. */
    public static final String SUPPORT_CHECK_NAME = "second_judgment";
    public static final String CONDITION_LEVELS_NAME = "condition_levels_v2";
    public static final String CONDITION_ROLES_NAME = "condition_roles_v1";
    public static final String OPPOSING_EVIDENCE_NAME = "opposing_evidence_v1";
    public static final String RECOMMENDATION_NAME = "recommendation_explanation_v2";
    public static final int MAX_CHOICES = 3;
    private static final int MAX_QUERY_LENGTH = 300;
    private static final int MAX_CHOICE_LENGTH = 40;
    // Longer than any 시·군·구 name; a sentence in this field is not a district and resolves to nothing.
    private static final int MAX_CITY_LENGTH = 20;
    public static final int MAX_CONDITIONS = 4;
    /** 종류까지 조건으로 적는다. */
    private static final int MAX_DECISION_CONDITIONS = MAX_CONDITIONS + 1;
    /** 조건 순번, 등급, 문장 번호 1~2개. 예: 2W7,9 */
    private static final String GRADE_PATTERN = "^[1-%d][%s][0-9]{1,4}(,[0-9]{1,4})?$".formatted(MAX_DECISION_CONDITIONS, ConditionGrade.codes());
    /** 한 문장에서 말하는 장소 종류로 넉넉하다. */
    private static final int MAX_PLACE_TYPES = 5;
    private static final int MAX_CONDITION_LENGTH = 40;
    /** 한 조건에 묶이는 내용으로 넉넉하다. */
    private static final int MAX_PARTS = 4;
    /** 12자 안팎으로 쓰게 하되 조금 넘었다고 답 전체를 버리지는 않는다. */
    private static final int MAX_LABEL_LENGTH = 20;
    private static final int MAX_SAID_LENGTH = 100;
    private static final int MAX_CITED_SENTENCES = 3;
    private static final int MAX_SENTENCE_ID = 9999;
    // 이유 두 문장과 주의 두 문장이면 장소 하나를 설명하기에 넉넉하다.
    private static final int MAX_FACTS = 4 * RecommendationJudge.RECOMMENDED_PLACES;
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private LiliTurnContract() {}

    public static JsonNode routerSchema() {
        return routerSchema(Arrays.asList(LiliBranch.values()));
    }

    /** The branches offered for one turn; a branch the server already knows cannot run is left out of the choices. */
    public static JsonNode routerSchema(List<LiliBranch> branches) {
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("branch", enumeration(branches));
        properties.put("intent", enumeration(ConversationIntent.finalValues()));
        properties.put("search_query", ToolSchemas.nullable(ToolSchemas.text(MAX_QUERY_LENGTH)));
        // LiLi names the area the user asked about; whether the data holds it is the server's check, not hers.
        properties.put("requested_region", ToolSchemas.nullable(labels(Sido.labels())));
        // The district as she heard it; the server matches it to the data and to the app's selected range.
        properties.put("requested_city", ToolSchemas.nullable(ToolSchemas.text(MAX_CITY_LENGTH)));
        properties.put("exclude_positions", excludePositions());
        properties.putAll(reply());
        return ToolSchemas.object(properties);
    }

    /** 1-based positions in the list the app displayed (DisplayedResult); the server maps them to place IDs. */
    private static ObjectNode excludePositions() {
        ObjectNode positions = JSON.objectNode().put("type", "array").put("maxItems", DisplayedResult.MAX_PLACES);
        positions.set("items", ToolSchemas.integer(DisplayedResult.FIRST_POSITION, DisplayedResult.MAX_PLACES));
        return positions;
    }

    public static JsonNode replySchema() {
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("intent", enumeration(ConversationIntent.finalValues()));
        properties.putAll(reply());
        return ToolSchemas.object(properties);
    }

    public static JsonNode bodyGuideSchema() {
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("mobility", enumeration(Arrays.asList(BodyGuide.MobilityNeed.values())));
        properties.put("rest_message", ToolSchemas.nullable(ToolSchemas.text(MAX_QUERY_LENGTH)));
        properties.put("rest_query", ToolSchemas.nullable(ToolSchemas.text(MAX_QUERY_LENGTH)));
        return ToolSchemas.object(properties);
    }

    /** 누구를 살펴야 하는지 먼저 적은 뒤 검색 문장을 쓰게 한다. */
    public static JsonNode bodyConditionSchema() {
        var properties = new LinkedHashMap<String, JsonNode>();
        // 누구와 가는지, 무슨 말을 했는지 먼저 적고 나서 정하게 한다.
        properties.put("company", enumeration(Arrays.asList(BodyCondition.Company.values())));
        properties.put("body_condition", ToolSchemas.nullable(ToolSchemas.text(MAX_SAID_LENGTH)));
        properties.put("hard_to_move", enumeration(Arrays.asList(BodyCondition.HardToMove.values())));
        properties.put("rest_message", ToolSchemas.nullable(ToolSchemas.text(MAX_QUERY_LENGTH)));
        properties.put("rest_query", ToolSchemas.nullable(ToolSchemas.text(MAX_QUERY_LENGTH)));
        return ToolSchemas.object(properties);
    }

    /** 근거 번호를 판정보다 먼저 쓰게 해, 판정을 정해 놓고 근거를 끼워 맞추지 않게 한다. */
    public static JsonNode judgmentSchema() {
        var judgment = new LinkedHashMap<String, JsonNode>();
        judgment.put("condition", ToolSchemas.integer(1, MAX_CONDITIONS));
        judgment.put("supports", sentenceIds(0));
        judgment.put("opposes", sentenceIds(0));
        judgment.put("verdict", enumeration(RecommendationJudge.Verdict.answers()));
        var place = new LinkedHashMap<String, JsonNode>();
        place.put("placeId", ToolSchemas.integer(1, Long.MAX_VALUE));
        place.put("judgments", array(ToolSchemas.object(judgment), 1, MAX_CONDITIONS));
        place.put("inconvenience", array(ToolSchemas.integer(1, MAX_SENTENCE_ID), 0, 1));
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("conditions", array(ToolSchemas.text(MAX_CONDITION_LENGTH), 1, MAX_CONDITIONS));
        properties.put("places", array(ToolSchemas.object(place), 1, RecommendationEvidence.JUDGED_PLACES));
        return ToolSchemas.object(properties);
    }

    /** 조건을 먼저 나누고 장소마다 등급을 고르게 한다. 적을 것이 없는 장소도 번호는 적어, 읽지 않고 넘어간 곳을 알 수 있게 한다. */
    public static JsonNode decisionSchema(List<String> placeTypes) {
        var properties = new LinkedHashMap<String, JsonNode>(decisionConditions(placeTypes));
        properties.putAll(decisionGrades(DecisionMethod.SINGLE_CALL.candidates()));
        return ToolSchemas.object(properties);
    }

    /** 조건과 장소 종류만 나누게 한다. */
    public static JsonNode decisionConditionsSchema(List<String> placeTypes) {
        return ToolSchemas.object(decisionConditions(placeTypes));
    }

    /** 이미 나눈 조건으로 받은 장소의 등급만 고르게 한다. */
    public static JsonNode decisionGradesSchema(int places) {
        return ToolSchemas.object(decisionGrades(places));
    }

    private static Map<String, JsonNode> decisionConditions(List<String> placeTypes) {
        var condition = new LinkedHashMap<String, JsonNode>();
        condition.put("text", ToolSchemas.text(MAX_CONDITION_LENGTH));
        condition.put("role", enumeration(Arrays.asList(DecisionRole.values())));
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("conditions", array(ToolSchemas.object(condition), 1, MAX_DECISION_CONDITIONS));
        properties.put("placeTypes", placeTypeIds(placeTypes));
        properties.put("excludedPlaceTypes", placeTypeIds(placeTypes));
        return properties;
    }

    private static Map<String, JsonNode> decisionGrades(int places) {
        var place = new LinkedHashMap<String, JsonNode>();
        place.put("placeId", placeId());
        place.put("inside", array(ToolSchemas.integer(1, MAX_SENTENCE_ID), 0, 1));
        place.put("grades", array(JSON.objectNode().put("type", "string").put("pattern", GRADE_PATTERN), 0, MAX_DECISION_CONDITIONS));
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("places", array(ToolSchemas.object(place), 0, places));
        properties.put("none", array(placeId(), 0, places));
        return properties;
    }

    private static JsonNode placeId() {
        return ToolSchemas.integer(1, Long.MAX_VALUE);
    }

    private static JsonNode placeTypeIds(List<String> placeTypes) {
        return placeTypes.isEmpty() ? array(ToolSchemas.text(1), 0, 0) : array(labels(placeTypes), 0, placeTypes.size());
    }

    /** 무엇이 빠졌는지 먼저 적은 뒤 판정하게 한다. missing은 빈 문자열일 수 있다. */
    public static JsonNode supportCheckSchema() {
        var item = new LinkedHashMap<String, JsonNode>();
        item.put("number", JSON.objectNode().put("type", "integer"));
        item.put("missing", JSON.objectNode().put("type", "string"));
        item.put("rating", labels(Arrays.stream(SecondJudgmentSupportCheck.Rating.values()).map(SecondJudgmentSupportCheck.Rating::label).toList()));
        ObjectNode items = JSON.objectNode().put("type", "array");
        items.set("items", ToolSchemas.object(item));
        return ToolSchemas.object(Map.of("items", items));
    }

    /** 받은 조건의 번호와 표에 있는 장소 종류만 답할 수 있다. 부분이 질문에서 나왔는지는 said로 서버가 다시 본다. */
    public static JsonNode conditionLevelsSchema(
            int conditions,
            Collection<String> placeTypes
    ) {
        var condition = new LinkedHashMap<String, JsonNode>();
        condition.put("id", ToolSchemas.integer(1, conditions));
        condition.put("role", enumeration(Arrays.asList(ConditionLevels.Role.values())));
        // 맞지 않으면 생기는 일을 먼저 쓰게 해, 단계를 낱말이 아니라 그 결과로 정하게 한다.
        var part = new LinkedHashMap<String, JsonNode>();
        part.put("said", ToolSchemas.text(MAX_SAID_LENGTH));
        part.put("basis", enumeration(Arrays.asList(ConditionLevels.Basis.values())));
        part.put("text", ToolSchemas.text(MAX_CONDITION_LENGTH));
        part.put("label", ToolSchemas.text(MAX_LABEL_LENGTH));
        part.put("ifNotMet", ToolSchemas.text(MAX_SAID_LENGTH));
        part.put("level", enumeration(Arrays.asList(ConditionLevels.Level.values())));
        condition.put("parts", array(ToolSchemas.object(part), 0, MAX_PARTS));
        var missed = new LinkedHashMap<String, JsonNode>();
        missed.put("said", ToolSchemas.text(MAX_SAID_LENGTH));
        missed.put("text", ToolSchemas.text(MAX_CONDITION_LENGTH));
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("conditions", array(ToolSchemas.object(condition), conditions, conditions));
        properties.put("missedMusts", array(ToolSchemas.object(missed), 0, MAX_CONDITIONS));
        properties.put("placeTypes", array(labels(List.copyOf(placeTypes)), 0, MAX_PLACE_TYPES));
        properties.put("excludedPlaceTypes", array(labels(List.copyOf(placeTypes)), 0, MAX_PLACE_TYPES));
        return ToolSchemas.object(properties);
    }

    /** @param placeTypes 사용자의 말에 나온 종류. 없으면 고를 것이 없어 빈 목록만 받는다 */
    public static JsonNode conditionRolesSchema(
            int conditions,
            List<String> placeTypes
    ) {
        var condition = new LinkedHashMap<String, JsonNode>();
        condition.put("id", ToolSchemas.integer(1, conditions));
        // 맞지 않으면 생기는 일을 먼저 쓰게 해, 이름표를 낱말이 아니라 그 결과로 정하게 한다.
        condition.put("ifNotMet", ToolSchemas.text(MAX_SAID_LENGTH));
        condition.put("role", enumeration(Arrays.asList(ConditionRoles.Role.values())));
        condition.put("label", ToolSchemas.text(MAX_LABEL_LENGTH));
        JsonNode types = placeTypes.isEmpty() ? array(ToolSchemas.text(1), 0, 0) : array(labels(placeTypes), 0, placeTypes.size());
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("conditions", array(ToolSchemas.object(condition), conditions, conditions));
        properties.put("anyOf", array(ToolSchemas.object(Map.of("ids", array(ToolSchemas.integer(1, conditions), 0, conditions))), 0, conditions));
        properties.put("missedBlockers", array(ToolSchemas.text(MAX_SAID_LENGTH), 0, MAX_CONDITIONS));
        properties.put("placeTypes", types);
        properties.put("excludedPlaceTypes", types);
        return ToolSchemas.object(properties);
    }

    public static JsonNode opposingEvidenceSchema(int places) {
        var opposing = new LinkedHashMap<String, JsonNode>();
        opposing.put("condition", ToolSchemas.integer(1, MAX_CONDITIONS * MAX_PARTS));
        opposing.put("sentence", ToolSchemas.integer(1, MAX_SENTENCE_ID));
        // 문장이 하는 말을 먼저 쓰게 해, 관련 없는 문장을 반대라고 하지 않게 한다.
        opposing.put("says", ToolSchemas.text(MAX_SAID_LENGTH));
        opposing.put("opposite", enumeration(Arrays.asList(OpposingEvidence.Opposite.values())));
        var place = new LinkedHashMap<String, JsonNode>();
        place.put("placeId", ToolSchemas.integer(1, Long.MAX_VALUE));
        place.put("opposes", array(ToolSchemas.object(opposing), 0, MAX_CONDITIONS));
        return ToolSchemas.object(Map.of("places", array(ToolSchemas.object(place), places, places)));
    }

    public static JsonNode recommendationSchema() {
        var fact = new LinkedHashMap<String, JsonNode>();
        fact.put("placeId", ToolSchemas.integer(1, Long.MAX_VALUE));
        fact.put("kind", enumeration(List.of(PlaceNote.Kind.REASON, PlaceNote.Kind.CAUTION)));
        fact.put("evidenceIds", sentenceIds(1));
        fact.put("text", ToolSchemas.text(DialogueCut.MAX_TEXT_LENGTH));
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("facts", array(ToolSchemas.object(fact), 0, MAX_FACTS));
        properties.put("talk", cutSchema());
        return ToolSchemas.object(properties);
    }

    /** 일정 초안을 소개하는 여러 컷. */
    public static JsonNode dialogueSchema() {
        return array(cutSchema(), DialogueCut.MIN_RESULT_CUTS, DialogueCut.MAX_RESULT_CUTS);
    }

    private static ObjectNode cutSchema() {
        var cut = new LinkedHashMap<String, JsonNode>();
        cut.put("text", ToolSchemas.text(DialogueCut.MAX_TEXT_LENGTH));
        cut.put("emotion", enumeration(Arrays.asList(CharacterEmotion.values())));
        return ToolSchemas.object(cut);
    }

    private static ObjectNode sentenceIds(int minimum) {
        return array(ToolSchemas.integer(1, MAX_SENTENCE_ID), minimum, MAX_CITED_SENTENCES);
    }

    private static ObjectNode array(
            JsonNode items,
            int minimum,
            int maximum
    ) {
        ObjectNode array = JSON.objectNode().put("type", "array").put("minItems", minimum).put("maxItems", maximum);
        array.set("items", items);
        return array;
    }

    private static Map<String, JsonNode> reply() {
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("emotion", enumeration(Arrays.asList(CharacterEmotion.values())));
        properties.put("message", ToolSchemas.text(DialogueCut.MAX_TEXT_LENGTH));
        ObjectNode choices = JSON.objectNode().put("type", "array").put("maxItems", MAX_CHOICES);
        choices.set("items", ToolSchemas.text(MAX_CHOICE_LENGTH));
        properties.put("choices", choices);
        return properties;
    }

    private static ObjectNode labels(List<String> values) {
        ObjectNode node = JSON.objectNode().put("type", "string");
        var allowed = node.putArray("enum");
        values.forEach(allowed::add);
        return node;
    }

    private static ObjectNode enumeration(List<? extends Enum<?>> values) {
        ObjectNode node = JSON.objectNode().put("type", "string");
        var allowed = node.putArray("enum");
        values.forEach(value -> allowed.add(value.name()));
        return node;
    }
}
