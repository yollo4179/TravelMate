package com.yollo.TravelMate.domain.conversation.service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.ai.llm.base.LlmProvider;
import com.yollo.TravelMate.ai.llm.base.ReusableAnswer;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.PromptTemplates;
import com.yollo.TravelMate.redis.RedisKeyType;

/**
 * 같은 사용자가 같은 날 같은 조건으로 같은 말을 다시 하면 LLM이 만든 검색 문장을 하루 동안 다시 쓴다.
 * 다시 물을 때마다 문장이 달라져 추천이 흔들리는 것을 막는다. 검색, 휴관 확인, 판정은 여기에 두지 않는다.
 */
@Component
public class RepeatedQuestions {

    private static final Logger log = LoggerFactory.getLogger(RepeatedQuestions.class);
    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    private static final Duration KEPT = Duration.ofHours(24);

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final String model;
    private final Clock clock;

    @Autowired
    public RepeatedQuestions(
            StringRedisTemplate redis,
            ObjectMapper mapper,
            @Value("${llm.provider:OPENAI}") LlmProvider provider,
            @Value("${openai.model:}") String openAiModel,
            @Value("${ollama.model:}") String ollamaModel
    ) {
        this(redis, mapper, String.join("/", provider.name(), openAiModel, ollamaModel), Clock.system(KOREA));
    }

    RepeatedQuestions(
            StringRedisTemplate redis,
            ObjectMapper mapper,
            String model,
            Clock clock
    ) {
        this.redis = redis;
        this.mapper = mapper;
        this.model = model;
        this.clock = clock;
    }

    /**
     * @param promptSha256 부를 프롬프트의 해시. 프롬프트가 바뀌면 다른 질문으로 본다
     * @param input LLM에 보낼 입력
     */
    public ReusableAnswer answer(
            String userUid,
            ConversationRequest request,
            String promptSha256,
            JsonNode input
    ) {
        // 지도 범위에는 중심 좌표가 있다. 좌표는 해시로도 남기지 않으므로 같은 범위인지 알 수 없어 매번 새로 묻는다.
        if (request.searchContext() != null && request.searchContext().area() != null) return ReusableAnswer.NONE;
        ObjectNode question = mapper.createObjectNode()
                .put("user", userUid)
                .put("message", request.message())
                .put("date", LocalDate.now(clock).toString())
                .put("model", model)
                .put("prompt", promptSha256)
                .put("radiusMeters", request.location() == null ? null : request.location().radiusMeters());
        question.set("history", mapper.valueToTree(request.history()));
        question.set("filters", mapper.valueToTree(request.searchContext()));
        question.set("input", input);
        return new Stored(RedisKeyType.REPEATED_QUESTION.make(PromptTemplates.sha256(question.toString())));
    }

    /** 저장소가 멈춰도 대화는 이어져야 하므로 실패하면 새로 묻는다. */
    private final class Stored implements ReusableAnswer {

        private final String key;

        private Stored(String key) {
            this.key = key;
        }

        @Override
        public Optional<String> find() {
            try {
                Optional<String> content = Optional.ofNullable(redis.opsForValue().get(key));
                content.ifPresent(found -> log.info("같은 질문이라 받아 둔 답을 다시 씀"));
                return content;
            } catch (RuntimeException exception) {
                log.warn("받아 둔 답을 읽지 못함: {}", exception.getClass().getSimpleName());
                return Optional.empty();
            }
        }

        @Override
        public void save(String content) {
            try {
                redis.opsForValue().set(key, content, KEPT);
            } catch (RuntimeException exception) {
                log.warn("답을 받아 두지 못함: {}", exception.getClass().getSimpleName());
            }
        }
    }
}
