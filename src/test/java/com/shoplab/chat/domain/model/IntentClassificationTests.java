package com.shoplab.chat.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.ModelIntentClass;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import org.junit.jupiter.api.Test;

/** The records keep the shape LAB-36 gave them and the model data of LAB-121 is optional. */
class IntentClassificationTests {

    @Test
    void theFiveArgumentConstructorLeavesTheModelDataEmpty() {
        IntentClassification classification = new IntentClassification(QueryIntent.PRODUCT, 0.8, "rule-based-v1",
                IntentFallbackReason.NONE, IntentFilterHints.empty());

        assertThat(classification.modelVersion()).isNull();
        assertThat(classification.predictedClass()).isNull();
        assertThat(classification.previousIntent()).isNull();
        assertThat(classification.usage()).isNull();
        assertThat(classification.isFallback()).isFalse();
    }

    @Test
    void nullsTakeTheDefaultsOfLab36() {
        IntentClassification classification = new IntentClassification(null, 0.0, " ", null, null);

        assertThat(classification.intent()).isEqualTo(QueryIntent.POLICY);
        assertThat(classification.classifierId()).isEqualTo("unknown");
        assertThat(classification.fallbackReason()).isEqualTo(IntentFallbackReason.NONE);
        assertThat(classification.hints()).isEqualTo(IntentFilterHints.empty());
    }

    @Test
    void asFallbackKeepsWhatTheModelPredicted() {
        IntentClassification predicted = new IntentClassification(QueryIntent.ORDER, 0.4, "ml-service",
                IntentFallbackReason.NONE, new IntentFilterHints(java.util.List.of("shipping"), null, null, null, null,
                        null), "3", ModelIntentClass.PEDIDO, QueryIntent.POLICY, null);

        IntentClassification fallback = predicted.asFallback(IntentFallbackReason.LOW_CONFIDENCE);

        assertThat(fallback.isFallback()).isTrue();
        assertThat(fallback.intent()).isEqualTo(QueryIntent.POLICY);
        assertThat(fallback.hints()).isEqualTo(IntentFilterHints.empty());
        assertThat(fallback.confidence()).isEqualTo(0.4);
        assertThat(fallback.classifierId()).isEqualTo("ml-service");
        assertThat(fallback.modelVersion()).isEqualTo("3");
        assertThat(fallback.predictedClass()).isEqualTo(ModelIntentClass.PEDIDO);
        assertThat(fallback.previousIntent()).isEqualTo(QueryIntent.POLICY);
    }

    @Test
    void withPreviousIntentOnlyChangesThePreviousIntent() {
        IntentClassification classification = new IntentClassification(QueryIntent.PRODUCT, 0.9, "ml-service",
                IntentFallbackReason.NONE, IntentFilterHints.empty(), "3", ModelIntentClass.PRODUCTO, null, null);

        IntentClassification withPrevious = classification.withPreviousIntent(QueryIntent.ORDER);

        assertThat(withPrevious.previousIntent()).isEqualTo(QueryIntent.ORDER);
        assertThat(withPrevious.intent()).isEqualTo(QueryIntent.PRODUCT);
        assertThat(withPrevious.modelVersion()).isEqualTo("3");
    }

    @Test
    void theThreeArgumentRequestHasNoPreviousQuestion() {
        IntentClassificationRequest request = new IntentClassificationRequest("hola", QueryIntent.POLICY, true);

        assertThat(request.previousQuestion()).isNull();
        assertThat(request.shortFollowUp()).isTrue();
    }
}
