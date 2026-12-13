package com.shoplab.chat.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.shoplab.chat.application.port.out.IntentClassifierException;
import com.shoplab.chat.application.port.out.IntentClassifierException.Kind;
import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.application.usecase.IntentPreviewRouter.PreviewRoute;
import com.shoplab.chat.application.usecase.IntentPreviewRouter.Variant;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.enums.ClassifierProvider;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.ModelIntentClass;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.infrastructure.out.intent.LlmIntentClassifier;
import com.shoplab.chat.infrastructure.out.intent.RuleBasedIntentClassifier;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

/** The four variants of the comparison routed as a turn would (specs/LAB-121, US5). */
class IntentPreviewRouterTests {

    private static final String QUESTION = "¿cuál es el plazo para devolver un producto?";

    private final IntentClassifierPort model = mock(IntentClassifierPort.class);
    private final LlmIntentClassifier llm = mock(LlmIntentClassifier.class);
    private final IntentClassifierPort rules = mock(IntentClassifierPort.class);

    private IntentRoutingProperties routing() {
        return new IntentRoutingProperties(true, 0.60, 0.45, Duration.ofMillis(200), true, true, true, false,
                List.of(), ClassifierProvider.RULES, "http://ml-service:8000", 0.80, null);
    }

    private IntentPreviewRouter router(Duration timeout) {
        return new IntentPreviewRouter(new RuleBasedIntentClassifier(), model, llm, routing(), timeout, 0.60);
    }

    private static IntentClassification fromModel(double confidence, ModelIntentClass predicted) {
        QueryIntent intent = predicted.toQueryIntent().orElse(QueryIntent.POLICY);
        return new IntentClassification(intent, confidence, IntentRoutingConstants.ML_SERVICE_CLASSIFIER_ID,
                predicted.toQueryIntent().isPresent() ? IntentFallbackReason.NONE : IntentFallbackReason.UNMAPPED_CLASS,
                IntentFilterHints.empty(), "3", predicted, null, null);
    }

    @Test
    void noneSearchesWithoutAFilterAndNeverCallsAClassifier() {
        PreviewRoute route = router(Duration.ofSeconds(1)).route(Variant.NONE, QUESTION, null).block();

        assertThat(route.plan().initialFilter()).isEqualTo(RetrievalFilterCriteria.defaultKnowledge());
        assertThat(route.plan().relaxedFilter()).isNull();
        assertThat(route.classification()).isNull();
        assertThat(route.plan().effectiveClassification().fallbackReason()).isEqualTo(IntentFallbackReason.DISABLED);
        verifyNoInteractions(model, llm);
    }

    @Test
    void rulesRouteWithTheClassifierOfLab36() {
        PreviewRoute route = router(Duration.ofSeconds(1)).route(Variant.RULES, QUESTION, null).block();

        assertThat(route.plan().initialFilter().sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_KNOWLEDGE);
        assertThat(route.plan().initialFilter().topics()).contains("returns");
        assertThat(route.plan().relaxedFilter()).isEqualTo(RetrievalFilterCriteria.defaultKnowledge());
        verifyNoInteractions(model, llm);
    }

    @Test
    void theModelRoutesWithItsOwnThreshold() {
        when(model.classifyAll(any())).thenReturn(Mono.just(List.of(fromModel(0.85, ModelIntentClass.POLITICA))));

        PreviewRoute confident = router(Duration.ofSeconds(1)).route(Variant.MODEL, QUESTION, null).block();

        assertThat(confident.plan().effectiveClassification().isFallback()).isFalse();
        assertThat(confident.classification().modelVersion()).isEqualTo("3");

        // 0.70 passes the shared 0.60 but not the 0.80 of the model.
        when(model.classifyAll(any())).thenReturn(Mono.just(List.of(fromModel(0.70, ModelIntentClass.POLITICA))));
        PreviewRoute unsure = router(Duration.ofSeconds(1)).route(Variant.MODEL, QUESTION, null).block();

        assertThat(unsure.plan().effectiveClassification().fallbackReason())
                .isEqualTo(IntentFallbackReason.LOW_CONFIDENCE);
        assertThat(unsure.plan().initialFilter()).isEqualTo(RetrievalFilterCriteria.defaultKnowledge());
    }

    @Test
    void anEscalationOfTheModelIsRoutedWithoutAFilterAndKeepsItsClass() {
        when(model.classifyAll(any())).thenReturn(Mono.just(List.of(fromModel(0.95, ModelIntentClass.ESCALADO))));

        PreviewRoute route = router(Duration.ofSeconds(1)).route(Variant.MODEL, "quiero una persona", null).block();

        assertThat(route.plan().effectiveClassification().fallbackReason())
                .isEqualTo(IntentFallbackReason.UNMAPPED_CLASS);
        assertThat(route.plan().effectiveClassification().predictedClass()).isEqualTo(ModelIntentClass.ESCALADO);
    }

    @Test
    void theLlmRoutesAndReportsItsTokens() {
        IntentClassification classification = new IntentClassification(QueryIntent.ORDER, 1.0,
                IntentRoutingConstants.LLM_CLASSIFIER_ID, IntentFallbackReason.NONE, IntentFilterHints.empty());
        when(llm.classifyWithUsage(any())).thenReturn(Mono.just(new LlmIntentClassifier.Result(classification,
                new com.shoplab.chat.domain.model.TokenUsage(100, 5))));

        PreviewRoute route = router(Duration.ofSeconds(1)).route(Variant.LLM, "¿dónde está mi pedido?", null).block();

        assertThat(route.plan().effectiveClassification().intent()).isEqualTo(QueryIntent.ORDER);
        assertThat(route.tokens().inputTokens()).isEqualTo(100);
        assertThat(route.plan().initialFilter().sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_KNOWLEDGE);
    }

    @Test
    void aFailingVariantDegradesToTheSearchWithoutAFilterAndSaysWhy() {
        when(model.classifyAll(any()))
                .thenReturn(Mono.error(new IntentClassifierException(Kind.NOT_READY, "status 503")));

        PreviewRoute route = router(Duration.ofSeconds(1)).route(Variant.MODEL, QUESTION, null).block();

        assertThat(route.plan().initialFilter()).isEqualTo(RetrievalFilterCriteria.defaultKnowledge());
        assertThat(route.plan().effectiveClassification().fallbackReason()).isEqualTo(IntentFallbackReason.ERROR);
        assertThat(route.plan().effectiveClassification().classifierId())
                .isEqualTo(IntentRoutingConstants.ML_SERVICE_CLASSIFIER_ID);
    }

    @Test
    void aSlowVariantDegradesAsATimeout() {
        when(model.classifyAll(any())).thenReturn(Mono.never());

        PreviewRoute route = router(Duration.ofMillis(50)).route(Variant.MODEL, QUESTION, null).block();

        assertThat(route.plan().effectiveClassification().fallbackReason()).isEqualTo(IntentFallbackReason.TIMEOUT);
    }

    @Test
    void aVariantWithoutItsClassifierDegradesAsAnError() {
        IntentPreviewRouter withoutModel = new IntentPreviewRouter(rules, null, null, routing(),
                Duration.ofSeconds(1), 0.60);

        assertThat(withoutModel.route(Variant.MODEL, QUESTION, null).block().plan().effectiveClassification()
                .fallbackReason()).isEqualTo(IntentFallbackReason.ERROR);
        assertThat(withoutModel.route(Variant.LLM, QUESTION, null).block().plan().effectiveClassification()
                .fallbackReason()).isEqualTo(IntentFallbackReason.ERROR);
    }

    @Test
    void theVariantNamesAreCaseInsensitiveAndAnythingElseIsUnknown() {
        assertThat(Variant.parse("Model")).contains(Variant.MODEL);
        assertThat(Variant.parse(" none ")).contains(Variant.NONE);
        assertThat(Variant.parse("bert")).isEmpty();
        assertThat(Variant.parse(null)).isEmpty();
    }

    @Test
    void thePreviousQuestionTravelsWithTheRequestToTheModel() {
        org.mockito.ArgumentCaptor<List<IntentClassificationRequest>> captor = org.mockito.ArgumentCaptor
                .forClass(List.class);
        when(model.classifyAll(captor.capture()))
                .thenReturn(Mono.just(List.of(fromModel(0.9, ModelIntentClass.PRODUCTO))));

        router(Duration.ofSeconds(1)).route(Variant.MODEL, "¿y en stock?", "busco zapatillas").block();

        assertThat(captor.getValue()).singleElement().satisfies(request ->
                assertThat(request.previousQuestion()).isEqualTo("busco zapatillas"));
    }
}
