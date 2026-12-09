package com.shoplab.chat.config;

import com.shoplab.chat.domain.model.enums.ClassifierProvider;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * Settings for intent classification and metadata-filtered retrieval routing under {@code shoplab.chat.intent-routing}
 * (specs/LAB-36). LAB-121 adds the choice of classifier ({@code classifier}: the rules by default, or the model served
 * by {@code ml-service} at {@code model-base-url}), a threshold of its own for the model and the gateway alias of the
 * LLM variant that only the retrieval preview uses.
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
        List<String> orderTopics,
        ClassifierProvider classifier,
        String modelBaseUrl,
        Double modelConfidenceThreshold,
        String llmModel) {

    public static final double DEFAULT_CONFIDENCE_THRESHOLD = 0.60;
    public static final double DEFAULT_PRODUCT_SIMILARITY_THRESHOLD = 0.45;
    public static final Duration DEFAULT_CLASSIFIER_TIMEOUT = Duration.ofMillis(200);
    public static final List<String> DEFAULT_ORDER_TOPICS = List.of("shipping", "returns", "payments", "warranty");

    public static final String DEFAULT_LLM_MODEL = "chat";

    /** The settings of LAB-36: the rules classify and the LAB-121 options keep their defaults. */
    public IntentRoutingProperties(Boolean enabled, Double confidenceThreshold, Double productSimilarityThreshold,
            Duration classifierTimeout, Boolean relaxPolicyFilters, Boolean relaxOrderFilters,
            Boolean relaxInferredProductCategory, Boolean relaxExplicitProductFilters, List<String> orderTopics) {
        this(enabled, confidenceThreshold, productSimilarityThreshold, classifierTimeout, relaxPolicyFilters,
                relaxOrderFilters, relaxInferredProductCategory, relaxExplicitProductFilters, orderTopics,
                null, null, null, null);
    }

    @ConstructorBinding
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
        classifier = classifier == null ? ClassifierProvider.RULES : classifier;
        modelBaseUrl = modelBaseUrl == null || modelBaseUrl.isBlank() ? null : modelBaseUrl.trim();
        llmModel = llmModel == null || llmModel.isBlank() ? DEFAULT_LLM_MODEL : llmModel.trim();
        if (confidenceThreshold < 0.0 || confidenceThreshold > 1.0) {
            throw new IllegalArgumentException("shoplab.chat.intent-routing.confidence-threshold must be in [0, 1]");
        }
        if (productSimilarityThreshold < 0.0 || productSimilarityThreshold > 1.0) {
            throw new IllegalArgumentException(
                    "shoplab.chat.intent-routing.product-similarity-threshold must be in [0, 1]");
        }
        if (modelConfidenceThreshold != null && (modelConfidenceThreshold < 0.0 || modelConfidenceThreshold > 1.0)) {
            throw new IllegalArgumentException(
                    "shoplab.chat.intent-routing.model-confidence-threshold must be in [0, 1]");
        }
        if (classifier == ClassifierProvider.MODEL && !isAbsoluteHttpUrl(modelBaseUrl)) {
            throw new IllegalArgumentException(
                    "shoplab.chat.intent-routing.model-base-url must be an absolute http(s) URL when the classifier"
                            + " is 'model'");
        }
    }

    /**
     * The confidence a classification needs to be used: the model's own threshold when the model classifies and one is
     * defined, the shared {@code confidence-threshold} otherwise (specs/LAB-121, research R7).
     */
    public double effectiveConfidenceThreshold() {
        return classifier == ClassifierProvider.MODEL && modelConfidenceThreshold != null
                ? modelConfidenceThreshold : confidenceThreshold;
    }

    private static boolean isAbsoluteHttpUrl(String value) {
        if (value == null) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            return uri.isAbsolute() && uri.getHost() != null
                    && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException invalid) {
            return false;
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
