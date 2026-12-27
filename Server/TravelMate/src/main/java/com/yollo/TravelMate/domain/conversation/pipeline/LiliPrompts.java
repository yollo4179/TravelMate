package com.yollo.TravelMate.domain.conversation.pipeline;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.core.io.DefaultResourceLoader;

/** Rendered LiLi system prompts. They belong to LILI_ROUTER_V1, so a new behavior gets a new versioned file. */
public final class LiliPrompts {
    public enum Prompt {
        ROUTER("classpath:conversation/prompts/v1-lili-router-system.txt"),
        FOLLOWUP("classpath:conversation/prompts/v1-lili-followup-system.txt"),
        JUDGMENT("classpath:conversation/prompts/v1-recommendation-judgment-system.txt"),
        /** 일반 판정과 한 글자도 다르지 않은 앞부분에 몸 상태의 원칙만 덧붙인다. */
        JUDGMENT_BODY_CONDITION(
                "classpath:conversation/prompts/v1-recommendation-judgment-system.txt",
                "classpath:conversation/prompts/v1-recommendation-judgment-body-condition.txt"
        ),
        BODY_CONDITION("classpath:conversation/prompts/v1-body-condition-system.txt"),
        SUPPORT_CHECK("classpath:conversation/prompts/v1-support-check-system.txt"),
        CONDITION_LEVELS("classpath:conversation/prompts/v2-condition-levels-system.txt"),
        OPPOSING_EVIDENCE("classpath:conversation/prompts/v1-opposing-evidence-system.txt"),
        RECOMMENDATION("classpath:conversation/prompts/v2-recommendation-explanation-system.txt");

        private final List<String> resources;

        Prompt(String... resources) {
            this.resources = List.of(resources);
        }
    }

    private LiliPrompts() {}

    public static String text(Prompt prompt) {
        return Holder.RENDERED.get(prompt);
    }

    public static String sha256(Prompt prompt) {
        return PromptTemplates.sha256(text(prompt));
    }

    private static final class Holder {
        private static final Map<Prompt, String> RENDERED = render();

        private static Map<Prompt, String> render() {
            var loader = new DefaultResourceLoader();
            var rendered = new EnumMap<Prompt, String>(Prompt.class);
            for (Prompt prompt : Prompt.values()) {
                String template = prompt.resources.stream().map(resource -> PromptTemplates.load(loader, resource)).collect(Collectors.joining());
                rendered.put(prompt, PromptTemplates.render(template, PromptVocabulary.tokens()));
            }
            return Map.copyOf(rendered);
        }
    }
}
