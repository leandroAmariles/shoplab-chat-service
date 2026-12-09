package com.shoplab.chat.application.usecase;

import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.TokenUsage;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.enums.ClassifierProvider;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.infrastructure.out.intent.LlmIntentClassifier;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import reactor.core.publisher.Mono;

/**
 * Routes a question the way a turn would for each variant the comparison measures: {@code none}, {@code rules},
 * {@code model} and {@code llm} (specs/LAB-121, contracts/preview-and-compare.md). It is evaluation-only: the variants
 * are not selected by the chat, a failing one degrades to the search without a filter and says why, and there is no
 * similarity threshold, as in LAB-37 and LAB-38, because what is measured is the order.
 */
public class IntentPreviewRouter {

    /** The variants a preview may ask for. */
    public enum Variant {
        NONE, RULES, MODEL, LLM;

        public static Optional<Variant> parse(String value) {
            if (value == null) {
                return Optional.empty();
            }
            for (Variant variant : values()) {
                if (variant.name().equalsIgnoreCase(value.trim())) {
                    return Optional.of(variant);
                }
            }
            return Optional.empty();
        }
    }

    /**
     * How the variant routed the question.
     *
     * @param tokens the tokens of an {@code llm} classification, {@code null} for the others
     */
    public record PreviewRoute(
            Variant variant,
            IntentFilterMapper.RoutingPlan plan,
            IntentClassification classification,
            long classifyMillis,
            TokenUsage tokens) {
    }

    private final IntentClassifierPort rules;
    private final IntentClassifierPort model;
    private final LlmIntentClassifier llm;
    private final IntentRoutingProperties routing;
    private final Duration timeout;
    private final double defaultSimilarityThreshold;

    /**
     * @param model the {@code ml-service} classifier, {@code null} when there is none
     * @param llm   the language-model classifier, {@code null} when there is no gateway
     */
    public IntentPreviewRouter(IntentClassifierPort rules, IntentClassifierPort model, LlmIntentClassifier llm,
            IntentRoutingProperties routing, Duration timeout, double defaultSimilarityThreshold) {
        this.rules = rules;
        this.model = model;
        this.llm = llm;
        this.routing = routing;
        this.timeout = timeout;
        this.defaultSimilarityThreshold = defaultSimilarityThreshold;
    }

    public Mono<PreviewRoute> route(Variant variant, String question, String previousQuestion) {
        if (variant == Variant.NONE) {
            return Mono.just(new PreviewRoute(variant, unfiltered(), null, 0, null));
        }
        long startedAt = System.nanoTime();
        IntentClassificationRequest request = new IntentClassificationRequest(question, null, false, previousQuestion);
        Mono<LlmIntentClassifier.Result> call = switch (variant) {
            case RULES -> rules.classify(request).map(c -> new LlmIntentClassifier.Result(c, null));
            case MODEL -> model == null ? Mono.error(new IllegalStateException("no model classifier"))
                    : Mono.defer(() -> model.classifyAll(List.of(request)))
                            .map(results -> new LlmIntentClassifier.Result(results.get(0), null));
            default -> llm == null ? Mono.error(new IllegalStateException("no llm classifier"))
                    : Mono.defer(() -> llm.classifyWithUsage(request));
        };
        IntentFilterMapper mapper = new IntentFilterMapper(propertiesFor(variant));
        return call.timeout(timeout)
                .onErrorResume(error -> Mono.just(new LlmIntentClassifier.Result(failed(variant, error), null)))
                .defaultIfEmpty(new LlmIntentClassifier.Result(failed(variant, null), null))
                .map(result -> new PreviewRoute(variant,
                        mapper.map(result.classification(), defaultSimilarityThreshold), result.classification(),
                        Duration.ofNanos(System.nanoTime() - startedAt).toMillis(), result.usage()));
    }

    /** The variant decides the threshold: the model has its own, the others share the common one. */
    private IntentRoutingProperties propertiesFor(Variant variant) {
        ClassifierProvider provider = variant == Variant.MODEL ? ClassifierProvider.MODEL : ClassifierProvider.RULES;
        String baseUrl = routing.modelBaseUrl() == null ? "http://localhost" : routing.modelBaseUrl();
        return new IntentRoutingProperties(true, routing.confidenceThreshold(), routing.productSimilarityThreshold(),
                routing.classifierTimeout(), routing.relaxPolicyFilters(), routing.relaxOrderFilters(),
                routing.relaxInferredProductCategory(), routing.relaxExplicitProductFilters(), routing.orderTopics(),
                provider, baseUrl, routing.modelConfidenceThreshold(), routing.llmModel());
    }

    private static IntentClassification failed(Variant variant, Throwable error) {
        IntentFallbackReason reason = error instanceof TimeoutException ? IntentFallbackReason.TIMEOUT
                : IntentFallbackReason.ERROR;
        String classifierId = switch (variant) {
            case MODEL -> IntentRoutingConstants.ML_SERVICE_CLASSIFIER_ID;
            case LLM -> IntentRoutingConstants.LLM_CLASSIFIER_ID;
            default -> IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID;
        };
        return new IntentClassification(QueryIntent.POLICY, 0.0, classifierId, reason, IntentFilterHints.empty());
    }

    /** No classifier: the search of before LAB-36, which is what {@code intent-routing.enabled=false} gives. */
    private IntentFilterMapper.RoutingPlan unfiltered() {
        IntentClassification classification = new IntentClassification(QueryIntent.POLICY, 0.0,
                IntentRoutingConstants.DISABLED_CLASSIFIER_ID, IntentFallbackReason.DISABLED,
                IntentFilterHints.empty());
        return new IntentFilterMapper.RoutingPlan(RetrievalFilterCriteria.defaultKnowledge(), null,
                defaultSimilarityThreshold, classification, false);
    }
}
