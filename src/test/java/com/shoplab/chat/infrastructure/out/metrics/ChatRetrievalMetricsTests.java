package com.shoplab.chat.infrastructure.out.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.enums.SearchMode;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** {@code shoplab.chat.retrieval.search}: one count per search for context, by mode and degradation (LAB-35). */
class ChatRetrievalMetricsTests {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MicrometerChatMetrics metrics = new MicrometerChatMetrics(registry);

    private double count(String mode, String degraded) {
        return registry.get("shoplab.chat.retrieval.search").tag("mode", mode).tag("degraded", degraded)
                .counter().count();
    }

    @Test
    void everySearchIsCountedByModeAndDegradation() {
        metrics.recordRetrievalSearch(SearchMode.VECTOR, false);
        metrics.recordRetrievalSearch(SearchMode.VECTOR, false);
        metrics.recordRetrievalSearch(SearchMode.HYBRID, false);
        metrics.recordRetrievalSearch(SearchMode.HYBRID, true);
        metrics.recordRetrievalSearch(SearchMode.HYBRID, true);
        metrics.recordRetrievalSearch(SearchMode.HYBRID, true);

        assertThat(count("vector", "false")).isEqualTo(2);
        assertThat(count("hybrid", "false")).isEqualTo(1);
        assertThat(count("hybrid", "true")).isEqualTo(3);
    }

    @Test
    void theOnlyTagsAreTheModeAndTheDegradation() {
        metrics.recordRetrievalSearch(SearchMode.HYBRID, true);

        Set<String> keys = registry.getMeters().stream().map(Meter::getId).flatMap(id -> id.getTags().stream())
                .map(Tag::getKey).collect(Collectors.toSet());

        assertThat(keys).containsExactlyInAnyOrder("mode", "degraded");
    }
}
