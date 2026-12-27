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
    /** 시험한 방법과 같은 요청이 되도록 시험 때의 이름을 그대로 쓴다. */
    public static final String SUPPORT_CHECK_NAME = "second_judgment";
    public static final String CONDITION_LEVELS_NAME = "condition_levels_v1";
    public static final String RECOMMENDATION_NAME = "recommendation_explanation_v2";
    public static final int MAX_CHOICES = 3;
    private static final int MAX_QUERY_LENGTH = 300;
    private static final int MAX_CHOICE_LENGTH = 40;
    // Longer than any 시·군·구 name; a sentence in this field is not a district and resolves to nothing.
    private static final int MAX_CITY_LENGTH = 20;
    public static final int MAX_CONDITIONS = 4;
    /** 한 문장에서 말하는 장소 종류로 넉넉하다. */
    private static final int MAX_PLACE_TYPES = 5;
    private static final int MAX_CONDITION_LENGTH = 40;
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

    /** 받은 조건의 번호와 표에 있는 장소 종류만 답할 수 있다. 조건 문구는 답에 넣지 않아 바꿀 수 없다. */
    public static JsonNode conditionLevelsSchema(
            int conditions,
            Collection<String> placeTypes
    ) {
        var condition = new LinkedHashMap<String, JsonNode>();
        condition.put("id", ToolSchemas.integer(1, conditions));
        condition.put("level", enumeration(Arrays.asList(ConditionLevels.Level.values())));
        condition.put("kind", enumeration(Arrays.asList(ConditionLevels.Kind.values())));
        var properties = new LinkedHashMap<String, JsonNode>();
        properties.put("conditions", array(ToolSchemas.object(condition), conditions, conditions));
        properties.put("placeTypes", array(labels(List.copyOf(placeTypes)), 0, MAX_PLACE_TYPES));
        properties.put("excludedPlaceTypes", array(labels(List.copyOf(placeTypes)), 0, MAX_PLACE_TYPES));
        return ToolSchemas.object(properties);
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
