package com.shoplab.chat.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class RerankPropertiesTests {

    @Test
    void theDefaultsAreOffTwentyCandidatesFiveFragmentsAndTwoSeconds() {
        RerankProperties properties = new RerankProperties(null, null, null, null, null);

        assertThat(properties.isEnabled()).isFalse();
        assertThat(properties.candidatePoolSize()).isEqualTo(20);
        assertThat(properties.finalTopK()).isEqualTo(5);
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.baseUrl()).isEqualTo("http://localhost:8087");
        assertThat(RerankProperties.disabled().isEnabled()).isFalse();
    }

    @Test
    void aBlankAddressIsTheDefaultOne() {
        assertThat(new RerankProperties(true, null, null, null, "  ").baseUrl()).isEqualTo("http://localhost:8087");
    }

    @Test
    void theValuesGivenAreKept() {
        RerankProperties properties = new RerankProperties(true, 10, 10, Duration.ofMillis(500),
                "http://rerank-service:8000");

        assertThat(properties.isEnabled()).isTrue();
        assertThat(properties.candidatePoolSize()).isEqualTo(10);
        assertThat(properties.finalTopK()).isEqualTo(10);
        assertThat(properties.timeout()).isEqualTo(Duration.ofMillis(500));
        assertThat(properties.baseUrl()).isEqualTo("http://rerank-service:8000");
    }

    @Test
    void thePoolMustFitWhatTheSearchCanReturn() {
        assertThatThrownBy(() -> new RerankProperties(true, 21, 5, null, null))
                .hasMessageContaining("shoplab.chat.rerank.candidate-pool-size").hasMessageContaining("21");
        assertThatThrownBy(() -> new RerankProperties(true, 0, 1, null, null))
                .hasMessageContaining("candidate-pool-size");
    }

    @Test
    void theFinalSizeMustBeAtLeastOneAndNoMoreThanThePool() {
        assertThatThrownBy(() -> new RerankProperties(true, 10, 11, null, null))
                .hasMessageContaining("shoplab.chat.rerank.final-top-k").hasMessageContaining("11");
        assertThatThrownBy(() -> new RerankProperties(true, 10, 0, null, null))
                .hasMessageContaining("final-top-k");
        assertThatThrownBy(() -> new RerankProperties(true, null, 21, null, null))
                .hasMessageContaining("final-top-k");
    }

    @Test
    void theTimeoutMustBePositive() {
        assertThatThrownBy(() -> new RerankProperties(true, null, null, Duration.ZERO, null))
                .hasMessageContaining("shoplab.chat.rerank.timeout");
        assertThatThrownBy(() -> new RerankProperties(true, null, null, Duration.ofMillis(-1), null))
                .hasMessageContaining("timeout");
    }
}
