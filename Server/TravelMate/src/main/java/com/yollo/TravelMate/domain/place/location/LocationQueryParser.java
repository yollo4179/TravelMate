package com.yollo.TravelMate.domain.place.location;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.ReusableAnswer;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.domain.conversation.pipeline.PromptTemplates;
import com.yollo.TravelMate.domain.conversation.tool.ToolSchemas;

/** 사용자의 말을 LLM으로 나눠 담는다. 현재 좌표는 프롬프트에 넣지 않는다. */
@Component
public class LocationQueryParser {

    private static final Logger log = LoggerFactory.getLogger(LocationQueryParser.class);
    /** 특징을 말하지 않았을 때 쓰라고 프롬프트에 정한 말. 둘을 함께 바꿔야 한다. */
    public static final String NO_FEATURE = "가볼 만한 곳";

    private static final String PROMPT = "classpath:conversation/prompts/v1-location-query-system.txt";
    private static final String SCHEMA_NAME = "location_query_v1";
    private static final int MAX_ATTEMPTS = 2;
    private static final int MAX_QUERY_LENGTH = 300;
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_PHRASE_LENGTH = 40;
    private static final int MAX_EXCLUDED = 10;
    /** 허용 범위를 넘는 값도 받아야 INVALID_RANGE로 알릴 수 있어 넉넉히 둔다. */
    private static final int MAX_SPOKEN_NUMBER = 1_000_000;

    private final LlmClient llm;
    private final ObjectMapper mapper;
    private final String systemPrompt;
    private final boolean requiresSpoken;
    private final StructuredOutput output = new StructuredOutput(SCHEMA_NAME, schema());

    public LocationQueryParser(
            LlmClient llm,
            ObjectMapper mapper,
            ResourceLoader resources,
            @Value("${travelmate.location.require-spoken:false}") boolean requiresSpoken
    ) {
        this.llm = llm;
        this.mapper = mapper;
        this.requiresSpoken = requiresSpoken;
        this.systemPrompt = PromptTemplates.load(resources, PROMPT);
    }

    public LocationQuery execute(LocationSearchRequest request) {
        return execute(request, ReusableAnswer.NONE);
    }

    public LocationQuery execute(
            LocationSearchRequest request,
            ReusableAnswer reusable
    ) {
        LocationQuery query = reusable.find().map(this::parse).orElseGet(() -> asked(request, reusable));
        return LocationMisreads.corrected(request.message(), query, requiresSpoken);
    }

    /** LLM에 보내는 말. 현재 좌표는 넣지 않는다. */
    public ObjectNode input(LocationSearchRequest request) {
        return mapper.createObjectNode()
                .put("message", request.message())
                .put("selected_place_provided", request.selectedPlaceId() != null);
    }

    public String promptSha256() {
        return PromptTemplates.sha256(systemPrompt);
    }

    /** 스키마에 맞지 않으면 한 번만 다시 부르고, 또 맞지 않으면 실패한다. */
    private LocationQuery asked(
            LocationSearchRequest request,
            ReusableAnswer reusable
    ) {
        List<LlmMessage> messages = List.of(
                LlmMessage.text(LlmMessage.Role.SYSTEM, systemPrompt),
                LlmMessage.text(LlmMessage.Role.USER, input(request).toString())
        );
        String content = IntStream.range(0, MAX_ATTEMPTS)
                .mapToObj(attempt -> llm.chat(messages, List.of(), output).content())
                .filter(answer -> parse(answer) != null)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("위치 조건을 형식에 맞게 받지 못했습니다."));
        reusable.save(content);
        return parse(content);
    }

    private LocationQuery parse(String content) {
        try {
            JsonNode answer = mapper.readTree(content);
            ToolSchemas.validate(output.schema(), answer);
            LocationQuery query = mapper.treeToValue(answer, LocationQuery.class);
            requireNameFor(query.location());
            return query;
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            // 응답 원문에는 사용자가 한 말이 들어 있어 남기지 않는다.
            log.warn("위치 조건 형식 오류: {}", exception.getClass().getSimpleName());
            return null;
        }
    }

    private static void requireNameFor(LocationQuery.Location location) {
        boolean missing = location.type() == LocationType.NAMED_PLACE && location.name() == null
                || location.type() == LocationType.ADMIN_AREA && location.city() == null;
        if (missing) throw new IllegalArgumentException("Location name is missing");
    }

    private static JsonNode schema() {
        ObjectNode excluded = JsonNodeFactory.instance.objectNode().put("type", "array").put("maxItems", MAX_EXCLUDED);
        excluded.set("items", ToolSchemas.text(MAX_NAME_LENGTH));
        return object(
                "semantic_query", ToolSchemas.text(MAX_QUERY_LENGTH),
                "location", object(
                        "type", enumeration(LocationType.values()),
                        "name", ToolSchemas.nullable(ToolSchemas.text(MAX_NAME_LENGTH)),
                        "city", ToolSchemas.nullable(ToolSchemas.text(MAX_PHRASE_LENGTH))
                ),
                "range", object(
                        "distance_meters", ToolSchemas.nullable(ToolSchemas.integer(0, MAX_SPOKEN_NUMBER)),
                        "walk_minutes", ToolSchemas.nullable(ToolSchemas.integer(0, MAX_SPOKEN_NUMBER / 100)),
                        "travel_mode", ToolSchemas.nullable(enumeration(TravelMode.values())),
                        "phrase", ToolSchemas.nullable(ToolSchemas.text(MAX_PHRASE_LENGTH))
                ),
                "exclude_place_names", excluded
        );
    }

    /** 이름과 정의를 번갈아 받는다. 적은 순서대로 LLM이 답을 만든다. */
    private static ObjectNode object(Object... namesAndDefinitions) {
        Map<String, JsonNode> properties = new LinkedHashMap<>();
        for (int index = 0; index < namesAndDefinitions.length; index += 2) {
            properties.put((String) namesAndDefinitions[index], (JsonNode) namesAndDefinitions[index + 1]);
        }
        return ToolSchemas.object(properties);
    }

    private static ObjectNode enumeration(Enum<?>[] values) {
        ObjectNode definition = JsonNodeFactory.instance.objectNode().put("type", "string");
        Arrays.stream(values).map(Enum::name).forEach(definition.putArray("enum")::add);
        return definition;
    }
}
