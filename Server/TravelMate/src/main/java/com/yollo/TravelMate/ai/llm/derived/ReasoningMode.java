package com.yollo.TravelMate.ai.llm.derived;

import java.util.Optional;

/** Model capabilities are explicit configuration; never guessed from a model name. */
public enum ReasoningMode {
        DISABLED("none"),     // Models supporting reasoning.effort=none.
        // Brief thinking before answering: better at reading ambiguous turns, at the cost of reasoning tokens and latency.
        // Reasoning tokens count toward max_output_tokens, so the output cap must leave room for them.
        LOW("low"),
        MEDIUM("medium"),
        UNSUPPORTED(null);    // Models without a reasoning parameter, such as GPT-4o-mini.

        private final String effort;

        ReasoningMode(String effort) {
                this.effort = effort;
        }

        /** The reasoning.effort value sent to the provider; empty when the model takes no reasoning parameter. */
        public Optional<String> effort() {
                return Optional.ofNullable(effort);
        }
}
