package com.shoplab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.infrastructure.out.metrics.MicrometerChatMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The intent metrics of specs/LAB-36 (contracts/configuration-observability.md): fixed names, closed sets of tag values
 * and nothing that could carry the text of a customer message.
 */
class ChatIntentMetricsTracingTests {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MicrometerChatMetrics metrics = new MicrometerChatMetrics(registry);

    private static IntentClassification classification(QueryIntent intent, IntentFallbackReason reason) {
        return new IntentClassification(intent, 0.8, "rule-based-v1", reason, IntentFilterHints.empty());
    }

    private Counter counter(String name, String outcome) {
        return registry.find(name).tag("outcome", outcome).counter();
    }

    @Test
    void aMatchedClassificationIsCountedByIntentOutcomeAndClassifier() {
        metrics.recordIntentClassification(classification(QueryIntent.PRODUCT, IntentFallbackReason.NONE));

        Counter counted = registry.find("shoplab.chat.intent.classifications")
                .tags("intent", "product", "outcome", "matched", "classifier", "rule-based-v1").counter();
        assertThat(counted).isNotNull();
        assertThat(counted.count()).isEqualTo(1.0);
    }

    @ParameterizedTest
    @EnumSource(IntentFallbackReason.class)
    void everyFallbackReasonHasAnOutcomeOfTheContract(IntentFallbackReason reason) {
        metrics.recordIntentClassification(classification(QueryIntent.POLICY, reason));

        Set<String> outcomes = registry.find("shoplab.chat.intent.classifications").counters().stream()
                .map(meter -> meter.getId().getTag("outcome")).collect(Collectors.toSet());
        assertThat(outcomes).hasSize(1).first().isIn("matched", "fallback_low_confidence", "fallback_error",
                "fallback_timeout", "disabled", "fallback_unmapped_class");
    }

    @Test
    void aRelaxationIsCountedAsAppliedOrExhausted() {
        metrics.recordIntentFilterRelaxation(QueryIntent.POLICY, true);
        metrics.recordIntentFilterRelaxation(QueryIntent.POLICY, false);

        assertThat(counter("shoplab.chat.intent.filter.relaxations", "applied").count()).isEqualTo(1.0);
        assertThat(counter("shoplab.chat.intent.filter.relaxations", "exhausted").count()).isEqualTo(1.0);
    }

    @Test
    void theDurationIsTimedByIntentAndAFallbackHasItsOwnTag() {
        metrics.recordIntentClassificationDuration(QueryIntent.ORDER, Duration.ofMillis(3));
        metrics.recordIntentClassificationDuration(null, Duration.ofMillis(5));

        Timer order = registry.find("shoplab.chat.intent.classification.duration").tag("intent", "order").timer();
        Timer fallback = registry.find("shoplab.chat.intent.classification.duration")
                .tag("intent", "fallback").timer();
        assertThat(order).isNotNull();
        assertThat(order.count()).isEqualTo(1);
        assertThat(fallback).isNotNull();
    }

    @Test
    void noIntentMetricCarriesATagOutsideTheClosedSets() {
        metrics.recordIntentClassification(classification(QueryIntent.ORDER, IntentFallbackReason.NONE));
        metrics.recordIntentFilterRelaxation(QueryIntent.PRODUCT, true);
        metrics.recordIntentClassificationDuration(QueryIntent.POLICY, Duration.ofMillis(1));

        Set<String> keys = registry.getMeters().stream().filter(meter -> meter.getId().getName().contains("intent"))
                .map(Meter::getId).flatMap(id -> id.getTags().stream()).map(Tag::getKey)
                .collect(Collectors.toSet());
        assertThat(keys).isSubsetOf("intent", "outcome", "classifier", "result");
    }

    // --- LAB-121 -----------------------------------------------------------------------------------------------

    @Test
    void anUnmappedClassIsCountedWithItsOwnOutcomeAndTheClassifierOfTheModel() {
        metrics.recordIntentClassification(new IntentClassification(QueryIntent.POLICY, 0.9, "ml-service",
                IntentFallbackReason.UNMAPPED_CLASS, IntentFilterHints.empty()));

        Counter counted = registry.find("shoplab.chat.intent.classifications")
                .tags("outcome", "fallback_unmapped_class", "classifier", "ml-service").counter();
        assertThat(counted).isNotNull();
        assertThat(counted.count()).isEqualTo(1.0);
    }

    @Test
    void theDurationCarriesTheClassifierAndTheShortFormUsesTheUnknownOne() {
        metrics.recordIntentClassificationDuration(QueryIntent.ORDER, Duration.ofMillis(3), "ml-service");
        metrics.recordIntentClassificationDuration(QueryIntent.ORDER, Duration.ofMillis(3));

        assertThat(registry.find("shoplab.chat.intent.classification.duration")
                .tags("intent", "order", "classifier", "ml-service").timer()).isNotNull();
        assertThat(registry.find("shoplab.chat.intent.classification.duration")
                .tags("intent", "order", "classifier", "unknown").timer()).isNotNull();
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ok", "timeout", "not_ready", "rejected",
            "server_error", "invalid_response", "error"})
    void everyResultOfACallToTheClassifierIsCountedWithTheOnlyTagResult(String result) {
        metrics.recordIntentClassifierCall(result);
        metrics.recordIntentClassifierCall(result);

        Counter counted = registry.find("shoplab.chat.intent.classifier.calls").tag("result", result).counter();
        assertThat(counted).isNotNull();
        assertThat(counted.count()).isEqualTo(2.0);
        assertThat(counted.getId().getTags()).hasSize(1);
    }

    @Test
    void everyKindOfFailureHasAResultInTheClosedVocabulary() {
        Set<String> vocabulary = Set.of("ok", "timeout", "not_ready", "rejected", "server_error", "invalid_response",
                "error");

        for (com.shoplab.chat.application.port.out.IntentClassifierException.Kind kind
                : com.shoplab.chat.application.port.out.IntentClassifierException.Kind.values()) {
            assertThat(vocabulary).contains(kind.tagValue());
        }
    }
}
