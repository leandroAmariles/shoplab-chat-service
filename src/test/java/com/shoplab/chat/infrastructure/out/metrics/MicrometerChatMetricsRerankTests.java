package com.shoplab.chat.infrastructure.out.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.enums.RerankFallbackReason;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** The reranking metrics (specs/LAB-38, US4): duration by outcome, and the sizes in and out. */
class MicrometerChatMetricsRerankTests {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MicrometerChatMetrics metrics = new MicrometerChatMetrics(registry);

    @Test
    void aSuccessfulStepIsTimedUnderTheOkOutcome() {
        metrics.recordRerank(Duration.ofMillis(300), null, 20, 5);

        assertThat(registry.get("shoplab.chat.rerank.duration").tag("outcome", "ok").timer()
                .totalTime(TimeUnit.MILLISECONDS)).isEqualTo(300.0);
    }

    @Test
    void eachFallbackReasonHasItsOwnOutcomeInLowerCase() {
        metrics.recordRerank(Duration.ofSeconds(2), RerankFallbackReason.TIMEOUT, 20, 5);
        metrics.recordRerank(Duration.ofMillis(5), RerankFallbackReason.UNAVAILABLE, 20, 5);
        metrics.recordRerank(Duration.ofMillis(300), RerankFallbackReason.INVALID_RESPONSE, 20, 5);

        assertThat(registry.get("shoplab.chat.rerank.duration").tag("outcome", "timeout").timer().count())
                .isEqualTo(1);
        assertThat(registry.get("shoplab.chat.rerank.duration").tag("outcome", "unavailable").timer().count())
                .isEqualTo(1);
        assertThat(registry.get("shoplab.chat.rerank.duration").tag("outcome", "invalid_response").timer().count())
                .isEqualTo(1);
    }

    @Test
    void theCandidatesSentAndTheFragmentsKeptAreDistributions() {
        metrics.recordRerank(Duration.ofMillis(300), null, 20, 5);
        metrics.recordRerank(Duration.ofMillis(300), null, 8, 5);

        assertThat(registry.get("shoplab.chat.rerank.candidates").summary().totalAmount()).isEqualTo(28.0);
        assertThat(registry.get("shoplab.chat.rerank.delivered").summary().totalAmount()).isEqualTo(10.0);
    }

    @Test
    void noMetricCarriesATextAsATag() {
        metrics.recordRerank(Duration.ofMillis(300), RerankFallbackReason.TIMEOUT, 20, 5);

        registry.getMeters().forEach(meter -> meter.getId().getTags()
                .forEach(tag -> assertThat(tag.getKey()).isEqualTo("outcome")));
    }
}
