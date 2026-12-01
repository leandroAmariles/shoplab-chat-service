package com.shoplab.chat.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for intent classification and metadata-filtered retrieval routing under {@code shoplab.chat.intent-routing}
 * (specs/LAB-36).
 */
@ConfigurationProperties("shoplab.chat.intent-routing")
public record IntentRoutingProperties(
        Boolean enabled,
        Double confidenceThreshold,
        Double productSimilarityThreshold,
        Duration classifierTimeout,
        Boolean relaxPolicyFilters,
        Boolean relaxOrderFilters,
        Boolean relaxInferredProductCategory,
        Boolean relaxExplicitProductFilters,
        List<String> orderTopics) {

    public static final double DEFAULT_CONFIDENCE_THRESHOLD = 0.60;
    public static final double DEFAULT_PRODUCT_SIMILARITY_THRESHOLD = 0.45;
    public static final Duration DEFAULT_CLASSIFIER_TIMEOUT = Duration.ofMillis(200);
    public static final List<String> DEFAULT_ORDER_TOPICS = List.of("shipping", "returns", "payments", "warranty");

    public IntentRoutingProperties {
        enabled = enabled == null || enabled;
        confidenceThreshold = confidenceThreshold == null ? DEFAULT_CONFIDENCE_THRESHOLD : confidenceThreshold;
        productSimilarityThreshold = productSimilarityThreshold == null
                ? DEFAULT_PRODUCT_SIMILARITY_THRESHOLD : productSimilarityThreshold;
        classifierTimeout = classifierTimeout == null || classifierTimeout.isNegative()
                || classifierTimeout.isZero() ? DEFAULT_CLASSIFIER_TIMEOUT : classifierTimeout;
        relaxPolicyFilters = relaxPolicyFilters == null || relaxPolicyFilters;
        relaxOrderFilters = relaxOrderFilters == null || relaxOrderFilters;
        relaxInferredProductCategory = relaxInferredProductCategory == null || relaxInferredProductCategory;
        relaxExplicitProductFilters = relaxExplicitProductFilters != null && relaxExplicitProductFilters;
        orderTopics = orderTopics == null || orderTopics.isEmpty()
                ? DEFAULT_ORDER_TOPICS : List.copyOf(orderTopics);
        if (confidenceThreshold < 0.0 || confidenceThreshold > 1.0) {
            throw new IllegalArgumentException("shoplab.chat.intent-routing.confidence-threshold must be in [0, 1]");
        }
        if (productSimilarityThreshold < 0.0 || productSimilarityThreshold > 1.0) {
            throw new IllegalArgumentException(
                    "shoplab.chat.intent-routing.product-similarity-threshold must be in [0, 1]");
        }
    }

    public static IntentRoutingProperties defaults() {
        return new IntentRoutingProperties(true, DEFAULT_CONFIDENCE_THRESHOLD,
                DEFAULT_PRODUCT_SIMILARITY_THRESHOLD, DEFAULT_CLASSIFIER_TIMEOUT,
                true, true, true, false, DEFAULT_ORDER_TOPICS);
    }

    public static IntentRoutingProperties disabled() {
        return new IntentRoutingProperties(false, DEFAULT_CONFIDENCE_THRESHOLD,
                DEFAULT_PRODUCT_SIMILARITY_THRESHOLD, DEFAULT_CLASSIFIER_TIMEOUT,
                true, true, true, false, DEFAULT_ORDER_TOPICS);
    }
}
