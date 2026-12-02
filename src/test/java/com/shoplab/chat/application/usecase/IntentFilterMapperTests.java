package com.shoplab.chat.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.usecase.IntentFilterMapper.RoutingPlan;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntentFilterMapperTests {

    private static final double DEFAULT_THRESHOLD = 0.60;

    private final IntentFilterMapper mapper = new IntentFilterMapper(IntentRoutingProperties.defaults());

    @Test
    void mapsPolicyWithHintsAndSingleStepKnowledgeRelaxation() {
        IntentClassification classification = new IntentClassification(
                QueryIntent.POLICY, 0.85, IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID,
                IntentFallbackReason.NONE,
                new IntentFilterHints(List.of("returns"), "policy", null, null, null, null));

        RoutingPlan plan = mapper.map(classification, DEFAULT_THRESHOLD);

        assertThat(plan.initialFilter().sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_KNOWLEDGE);
        assertThat(plan.initialFilter().topics()).containsExactly("returns");
        assertThat(plan.initialFilter().documentType()).isEqualTo("policy");
        assertThat(plan.similarityThreshold()).isEqualTo(0.60);
        assertThat(plan.relaxedFilter()).isEqualTo(RetrievalFilterCriteria.defaultKnowledge());
    }

    @Test
    void mapsProductWithLowerThresholdAndProtectsExplicitProductConstraintsFromRelaxation() {
        IntentClassification explicit = new IntentClassification(
                QueryIntent.PRODUCT, 0.90, IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID,
                IntentFallbackReason.NONE,
                new IntentFilterHints(List.of(), null, "fashion_shoes", null, new BigDecimal("200"), true));

        RoutingPlan explicitPlan = mapper.map(explicit, DEFAULT_THRESHOLD);

        assertThat(explicitPlan.initialFilter().sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_PRODUCT);
        assertThat(explicitPlan.initialFilter().category()).isEqualTo("fashion_shoes");
        assertThat(explicitPlan.initialFilter().maxPrice()).isEqualByComparingTo(new BigDecimal("200"));
        assertThat(explicitPlan.initialFilter().inStock()).isTrue();
        assertThat(explicitPlan.similarityThreshold()).isEqualTo(0.45);
        assertThat(explicitPlan.hasExplicitProductFilters()).isTrue();
        assertThat(explicitPlan.relaxedFilter()).isNull();

        IntentClassification categoryOnly = new IntentClassification(
                QueryIntent.PRODUCT, 0.80, IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID,
                IntentFallbackReason.NONE,
                new IntentFilterHints(List.of(), null, "fashion_shoes", null, null, null));

        RoutingPlan categoryPlan = mapper.map(categoryOnly, DEFAULT_THRESHOLD);
        assertThat(categoryPlan.hasExplicitProductFilters()).isFalse();
        assertThat(categoryPlan.relaxedFilter()).isEqualTo(RetrievalFilterCriteria.defaultProduct());
        assertThat(categoryPlan.relaxedFilter().sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_PRODUCT);
    }

    @Test
    void mapsOrderToKnowledgeOrderTopicsOnlyAndNeverProduct() {
        IntentClassification classification = new IntentClassification(
                QueryIntent.ORDER, 0.90, IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID,
                IntentFallbackReason.NONE, IntentFilterHints.empty());

        RoutingPlan plan = mapper.map(classification, DEFAULT_THRESHOLD);

        assertThat(plan.initialFilter().sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_KNOWLEDGE);
        assertThat(plan.initialFilter().topics()).containsExactly("shipping", "returns", "payments", "warranty");
        assertThat(plan.similarityThreshold()).isEqualTo(0.60);
        assertThat(plan.relaxedFilter()).isEqualTo(RetrievalFilterCriteria.defaultKnowledge());
    }

    @Test
    void fallsBackToDefaultKnowledgeWithoutSecondaryFiltersOnLowConfidenceOrDisabled() {
        IntentClassification lowConfidence = new IntentClassification(
                QueryIntent.PRODUCT, 0.40, IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID,
                IntentFallbackReason.NONE,
                new IntentFilterHints(List.of(), null, "fashion_shoes", null, null, null));

        RoutingPlan fallbackPlan = mapper.map(lowConfidence, DEFAULT_THRESHOLD);
        assertThat(fallbackPlan.initialFilter()).isEqualTo(RetrievalFilterCriteria.defaultKnowledge());
        assertThat(fallbackPlan.relaxedFilter()).isNull();
        assertThat(fallbackPlan.similarityThreshold()).isEqualTo(0.60);
        assertThat(fallbackPlan.effectiveClassification().fallbackReason())
                .isEqualTo(IntentFallbackReason.LOW_CONFIDENCE);

        IntentFilterMapper disabledMapper = new IntentFilterMapper(IntentRoutingProperties.disabled());
        RoutingPlan disabledPlan = disabledMapper.map(new IntentClassification(
                QueryIntent.PRODUCT, 0.95, IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID,
                IntentFallbackReason.NONE, IntentFilterHints.empty()), DEFAULT_THRESHOLD);
        assertThat(disabledPlan.initialFilter()).isEqualTo(RetrievalFilterCriteria.defaultKnowledge());
        assertThat(disabledPlan.effectiveClassification().fallbackReason()).isEqualTo(IntentFallbackReason.DISABLED);
        assertThat(disabledPlan.similarityThreshold()).isEqualTo(0.60);
    }

    @Test
    void respectsRelaxExplicitProductFiltersFlagWhenEnabled() {
        IntentRoutingProperties props = new IntentRoutingProperties(
                true, 0.60, 0.45, Duration.ofMillis(200), true, true, true, true, List.of("shipping"));
        IntentFilterMapper customMapper = new IntentFilterMapper(props);
        IntentClassification explicit = new IntentClassification(
                QueryIntent.PRODUCT, 0.90, IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID,
                IntentFallbackReason.NONE,
                new IntentFilterHints(List.of(), null, "fashion_shoes", null, new BigDecimal("200"), true));

        RoutingPlan plan = customMapper.map(explicit, DEFAULT_THRESHOLD);

        assertThat(plan.relaxedFilter()).isEqualTo(RetrievalFilterCriteria.defaultProduct());
    }
}
