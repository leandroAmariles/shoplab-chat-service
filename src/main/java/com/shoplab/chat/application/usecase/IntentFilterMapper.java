package com.shoplab.chat.application.usecase;

import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import java.util.List;

/**
 * Translates an {@link IntentClassification} and {@link IntentRoutingProperties} into an initial retrieval filter,
 * an optional single-step relaxed filter within the same {@code sourceType}, and the applicable similarity threshold
 * (specs/LAB-36).
 */
public class IntentFilterMapper {

    private final IntentRoutingProperties properties;

    public IntentFilterMapper(IntentRoutingProperties properties) {
        this.properties = properties == null ? IntentRoutingProperties.defaults() : properties;
    }

    public RoutingPlan map(IntentClassification classification, double defaultSimilarityThreshold) {
        if (!properties.enabled()) {
            IntentClassification disabled = new IntentClassification(
                    QueryIntent.POLICY, 0.0, IntentRoutingConstants.DISABLED_CLASSIFIER_ID,
                    IntentFallbackReason.DISABLED, IntentFilterHints.empty());
            return new RoutingPlan(RetrievalFilterCriteria.defaultKnowledge(), null,
                    defaultSimilarityThreshold, disabled, false);
        }
        if (classification == null || classification.isFallback()
                || classification.confidence() < properties.confidenceThreshold()) {
            IntentFallbackReason reason = classification == null
                    ? IntentFallbackReason.ERROR
                    : classification.isFallback()
                            ? classification.fallbackReason()
                            : IntentFallbackReason.LOW_CONFIDENCE;
            String classifierId = classification == null ? "unknown" : classification.classifierId();
            double confidence = classification == null ? 0.0 : classification.confidence();
            IntentClassification fallback = new IntentClassification(
                    QueryIntent.POLICY, confidence, classifierId, reason, IntentFilterHints.empty());
            return new RoutingPlan(RetrievalFilterCriteria.defaultKnowledge(), null,
                    defaultSimilarityThreshold, fallback, false);
        }

        return switch (classification.intent()) {
            case POLICY -> mapPolicy(classification, defaultSimilarityThreshold);
            case PRODUCT -> mapProduct(classification);
            case ORDER -> mapOrder(classification, defaultSimilarityThreshold);
        };
    }

    private RoutingPlan mapPolicy(IntentClassification classification, double defaultSimilarityThreshold) {
        IntentFilterHints hints = classification.hints();
        RetrievalFilterCriteria initial = new RetrievalFilterCriteria(
                RetrievalFilterCriteria.SOURCE_KNOWLEDGE,
                hints.topics(),
                hints.documentType(),
                null,
                null,
                null,
                null);
        RetrievalFilterCriteria relaxed = initial.hasSecondaryFilters() && properties.relaxPolicyFilters()
                ? RetrievalFilterCriteria.defaultKnowledge()
                : null;
        return new RoutingPlan(initial, relaxed, defaultSimilarityThreshold, classification, false);
    }

    private RoutingPlan mapProduct(IntentClassification classification) {
        IntentFilterHints hints = classification.hints();
        boolean hasExplicit = hints.hasExplicitProductConstraints();
        RetrievalFilterCriteria initial = new RetrievalFilterCriteria(
                RetrievalFilterCriteria.SOURCE_PRODUCT,
                List.of(),
                null,
                hints.category(),
                hints.minPrice(),
                hints.maxPrice(),
                hints.inStock());
        RetrievalFilterCriteria relaxed = null;
        if (!hasExplicit && hints.category() != null && properties.relaxInferredProductCategory()) {
            relaxed = RetrievalFilterCriteria.defaultProduct();
        } else if (hasExplicit && properties.relaxExplicitProductFilters()) {
            relaxed = RetrievalFilterCriteria.defaultProduct();
        }
        return new RoutingPlan(initial, relaxed, properties.productSimilarityThreshold(), classification, hasExplicit);
    }

    private RoutingPlan mapOrder(IntentClassification classification, double defaultSimilarityThreshold) {
        RetrievalFilterCriteria initial = new RetrievalFilterCriteria(
                RetrievalFilterCriteria.SOURCE_KNOWLEDGE,
                properties.orderTopics(),
                null,
                null,
                null,
                null,
                null);
        RetrievalFilterCriteria relaxed = properties.relaxOrderFilters()
                ? RetrievalFilterCriteria.defaultKnowledge()
                : null;
        return new RoutingPlan(initial, relaxed, defaultSimilarityThreshold, classification, false);
    }

    /**
     * Resulting retrieval plan for one turn: initial filter, optional single-step relaxation within the same
     * {@code sourceType}, applicable similarity threshold, and effective classification metadata.
     */
    public record RoutingPlan(
            RetrievalFilterCriteria initialFilter,
            RetrievalFilterCriteria relaxedFilter,
            double similarityThreshold,
            IntentClassification effectiveClassification,
            boolean hasExplicitProductFilters) {
    }
}
