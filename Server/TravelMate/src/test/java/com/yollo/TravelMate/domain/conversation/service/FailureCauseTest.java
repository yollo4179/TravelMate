package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.yollo.TravelMate.ai.llm.budget.ProviderRejectedException;

class FailureCauseTest {

    @Test
    void theLogSaysWhatFailedAndWhereButNotTheMessage() {
        var failure = new IllegalStateException("내 근처 37.5773804", new ProviderRejectedException("status=429"));

        assertThat(FailureCause.of(failure))
                .startsWith("IllegalStateException(FailureCauseTest.java:")
                .contains(" <- ProviderRejectedException(FailureCauseTest.java:")
                .endsWith("status=429")
                .doesNotContain("37.57", "내 근처");
    }
}
