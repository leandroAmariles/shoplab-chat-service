package com.shoplab.chat.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shoplab.chat.domain.model.enums.ClassifierProvider;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The classifier choice and its threshold (specs/LAB-121, research R7). */
class IntentRoutingPropertiesTests {

    private static IntentRoutingProperties properties(ClassifierProvider classifier, String modelBaseUrl,
            Double modelThreshold) {
        return new IntentRoutingProperties(true, 0.6, 0.45, Duration.ofMillis(200), true, true, true, false,
                List.of(), classifier, modelBaseUrl, modelThreshold, null);
    }

    @Test
    void theRulesClassifyByDefaultAndTheThresholdIsTheSharedOne() {
        IntentRoutingProperties defaults = IntentRoutingProperties.defaults();

        assertThat(defaults.classifier()).isEqualTo(ClassifierProvider.RULES);
        assertThat(defaults.modelBaseUrl()).isNull();
        assertThat(defaults.modelConfidenceThreshold()).isNull();
        assertThat(defaults.llmModel()).isEqualTo("chat");
        assertThat(defaults.effectiveConfidenceThreshold())
                .isEqualTo(IntentRoutingProperties.DEFAULT_CONFIDENCE_THRESHOLD);
    }

    @Test
    void theNineArgumentConstructorOfLab36KeepsWorking() {
        IntentRoutingProperties legacy = new IntentRoutingProperties(true, 0.7, 0.5, Duration.ofSeconds(1), true,
                true, true, false, List.of("shipping"));

        assertThat(legacy.classifier()).isEqualTo(ClassifierProvider.RULES);
        assertThat(legacy.effectiveConfidenceThreshold()).isEqualTo(0.7);
    }

    @Test
    void theModelUsesItsOwnThresholdWhenItHasOne() {
        assertThat(properties(ClassifierProvider.MODEL, "http://ml-service:8000", 0.8)
                .effectiveConfidenceThreshold()).isEqualTo(0.8);
    }

    @Test
    void theModelFallsBackToTheSharedThresholdWhenItHasNone() {
        assertThat(properties(ClassifierProvider.MODEL, "http://ml-service:8000", null)
                .effectiveConfidenceThreshold()).isEqualTo(0.6);
    }

    @Test
    void theModelThresholdHasNoEffectOnTheRules() {
        assertThat(properties(ClassifierProvider.RULES, null, 0.95).effectiveConfidenceThreshold()).isEqualTo(0.6);
    }

    @Test
    void theBoundsOfTheModelThresholdAreAccepted() {
        assertThat(properties(ClassifierProvider.MODEL, "http://ml:8000", 0.0).effectiveConfidenceThreshold())
                .isZero();
        assertThat(properties(ClassifierProvider.MODEL, "http://ml:8000", 1.0).effectiveConfidenceThreshold())
                .isEqualTo(1.0);
    }

    @ParameterizedTest
    @ValueSource(doubles = {-0.01, 1.01})
    void aModelThresholdOutsideZeroAndOneStopsTheStart(double threshold) {
        assertThatThrownBy(() -> properties(ClassifierProvider.MODEL, "http://ml:8000", threshold))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("shoplab.chat.intent-routing.model-confidence-threshold");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "ml-service:8000", "/relative", "ftp://ml:8000", "http://"})
    void theModelClassifierNeedsAnAbsoluteHttpAddress(String baseUrl) {
        assertThatThrownBy(() -> properties(ClassifierProvider.MODEL, baseUrl, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("shoplab.chat.intent-routing.model-base-url");
    }

    @Test
    void theModelClassifierWithoutAnAddressStopsTheStart() {
        assertThatThrownBy(() -> properties(ClassifierProvider.MODEL, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("model-base-url");
    }

    @Test
    void theRulesDoNotNeedAnAddress() {
        assertThat(properties(ClassifierProvider.RULES, "   ", null).modelBaseUrl()).isNull();
    }

    @Test
    void theSharedThresholdKeepsItsOwnValidation() {
        assertThatThrownBy(() -> new IntentRoutingProperties(true, 1.5, 0.45, null, null, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("confidence-threshold");
    }

    @Test
    void aBlankLlmAliasTakesTheDefault() {
        IntentRoutingProperties properties = new IntentRoutingProperties(true, 0.6, 0.45, null, null, null, null,
                null, null, null, null, null, "  ");

        assertThat(properties.llmModel()).isEqualTo(IntentRoutingProperties.DEFAULT_LLM_MODEL);
    }
}
