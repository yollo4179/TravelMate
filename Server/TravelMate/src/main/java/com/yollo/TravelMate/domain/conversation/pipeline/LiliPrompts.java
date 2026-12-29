package com.yollo.TravelMate.domain.conversation.pipeline;

import java.util.EnumMap;
import java.util.Map;
import org.springframework.core.io.DefaultResourceLoader;

/** Rendered LiLi system prompts. They belong to LILI_ROUTER_V1, so a new behavior gets a new versioned file. */
public final class LiliPrompts {
    public enum Prompt {
        ROUTER("classpath:conversation/prompts/v1-lili-router-system.txt"),
        FOLLOWUP("classpath:conversation/prompts/v1-lili-followup-system.txt"),
        JUDGMENT("classpath:conversation/prompts/v1-recommendation-judgment-system.txt"),
        DECISION("classpath:conversation/prompts/v1-decision-system.txt"),
        DECISION_CONDITIONS("classpath:conversation/prompts/v2-decision-conditions-system.txt"),
        DECISION_GRADES("classpath:conversation/prompts/v2-decision-grades-system.txt"),
        BODY_GUIDE("classpath:conversation/prompts/v2-body-condition-system.txt"),
        BODY_CONDITION("classpath:conversation/prompts/v4-body-condition-system.txt"),
        SUPPORT_CHECK("classpath:conversation/prompts/v1-support-check-system.txt"),
        CONDITION_LEVELS("classpath:conversation/prompts/v2-condition-levels-system.txt"),
        CONDITION_ROLES("classpath:conversation/prompts/v1-condition-roles-system.txt"),
        OPPOSING_EVIDENCE("classpath:conversation/prompts/v1-opposing-evidence-system.txt"),
        RECOMMENDATION("classpath:conversation/prompts/v2-recommendation-explanation-system.txt");

        private final String resource;

        Prompt(String resource) {
            this.resource = resource;
        }

        public String resource() {
            return resource;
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
                rendered.put(prompt, PromptTemplates.render(PromptTemplates.load(loader, prompt.resource()), PromptVocabulary.tokens()));
            }
            return Map.copyOf(rendered);
        }
    }
}
