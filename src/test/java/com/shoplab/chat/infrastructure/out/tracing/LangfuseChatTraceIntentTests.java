package com.shoplab.chat.infrastructure.out.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.TurnTrace;
import com.shoplab.chat.config.TracingProperties;
import com.shoplab.chat.domain.model.ChatEvent;
import com.shoplab.chat.domain.model.ChatEvent.DoneEvent;
import com.shoplab.chat.domain.model.ChatEvent.TokenEvent;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.RetrievalTrace;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/** The additive attributes of specs/LAB-36 on the {@code chat-turn} and {@code retrieval} spans. */
class LangfuseChatTraceIntentTests {

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private final DerivedTraceIdGenerator ids = new DerivedTraceIdGenerator();
    private final SdkTracerProvider provider = SdkTracerProvider.builder().setIdGenerator(ids)
            .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
    private final LangfuseChatTrace trace = new LangfuseChatTrace(provider, ids, new TracingProperties(true, null,
            "pk-lf-public", "sk-lf-secret", "dev", 20_000, null, null, null, null, null, null));

    @AfterEach
    void close() {
        provider.close();
    }

    private void run(Function<TurnTrace, Flux<ChatEvent>> turn) {
        StepVerifier.create(trace.traceTurn(new StreamChatCommand("busco zapatillas", "req-36"), turn))
                .thenConsumeWhile(event -> true).verifyComplete();
    }

    private SpanData span(String name) {
        return exporter.getFinishedSpanItems().stream().filter(item -> item.getName().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no span " + name));
    }

    private static String attr(SpanData span, AttributeKey<String> key) {
        return span.getAttributes().get(key);
    }

    private static Flux<ChatEvent> answer() {
        return Flux.just(new TokenEvent("Estas zapatillas."), new DoneEvent(1));
    }

    private static RetrievalTrace retrieval() {
        return new RetrievalTrace("busco zapatillas", 2,
                List.of(new ContextFragment("catalog:olist", "Fashion shoes", "Ref. 1e9e8ef0", 1, "Texto.", 0.8)),
                false);
    }

    @Test
    void theRootCarriesTheIntentItsConfidenceTheClassifierAndTheFallback() {
        run(turn -> {
            turn.intentRouting(new IntentClassification(QueryIntent.PRODUCT, 0.85, "rule-based-v1",
                    IntentFallbackReason.NONE, IntentFilterHints.empty()));
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        SpanData root = span("chat-turn");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent"))).isEqualTo("product");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_confidence"))).isEqualTo("0.85");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_classifier"))).isEqualTo("rule-based-v1");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_fallback"))).isEqualTo("none");
    }

    @Test
    void aFallbackIsReportedWithItsReason() {
        run(turn -> {
            turn.intentRouting(new IntentClassification(QueryIntent.POLICY, 0.0, "unknown",
                    IntentFallbackReason.TIMEOUT, IntentFilterHints.empty()));
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        SpanData root = span("chat-turn");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_fallback"))).isEqualTo("timeout");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent"))).isEqualTo("policy");
    }

    @Test
    void theRetrievalSpanCarriesTheOriginTheFiltersAndTheRelaxation() {
        run(turn -> {
            turn.retrievalFilter("PRODUCT", true, true);
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        SpanData retrieval = span("retrieval");
        assertThat(attr(retrieval, LangfuseAttributes.observationMetadata("filter_source_type")))
                .isEqualTo("product");
        assertThat(attr(retrieval, LangfuseAttributes.observationMetadata("filter_applied"))).isEqualTo("true");
        assertThat(attr(retrieval, LangfuseAttributes.observationMetadata("filter_relaxed"))).isEqualTo("true");
    }

    @Test
    void aTurnWithoutRoutingKeepsTheTraceOfBeforeLab36() {
        run(turn -> {
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        assertThat(attr(span("chat-turn"), LangfuseAttributes.traceMetadata("intent"))).isNull();
        assertThat(attr(span("retrieval"), LangfuseAttributes.observationMetadata("filter_source_type"))).isNull();
    }

    @Test
    void theAttributesNeverCarryTheTextOfTheMessage() {
        run(turn -> {
            turn.intentRouting(new IntentClassification(QueryIntent.PRODUCT, 0.85, "rule-based-v1",
                    IntentFallbackReason.NONE, IntentFilterHints.empty()));
            turn.retrievalFilter("PRODUCT", true, false);
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        String metadataOfIntent = attr(span("chat-turn"), LangfuseAttributes.traceMetadata("intent")) + attr(
                span("retrieval"), LangfuseAttributes.observationMetadata("filter_source_type"));
        assertThat(metadataOfIntent).doesNotContain("zapatillas");
    }

    // --- LAB-121 -----------------------------------------------------------------------------------------------

    private static IntentClassification fromModel(IntentFallbackReason reason, QueryIntent intent, double confidence,
            com.shoplab.chat.domain.model.enums.ModelIntentClass predicted) {
        return new IntentClassification(intent, confidence, "ml-service", reason, IntentFilterHints.empty(), "3",
                predicted, null, null);
    }

    @Test
    void theVersionOfTheModelAndTheClassItPredictedAreRecordedWhenItAnswered() {
        run(turn -> {
            turn.intentRouting(fromModel(IntentFallbackReason.NONE, QueryIntent.ORDER, 0.9,
                    com.shoplab.chat.domain.model.enums.ModelIntentClass.PEDIDO));
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        SpanData root = span("chat-turn");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_model_version"))).isEqualTo("3");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_predicted"))).isEqualTo("pedido");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_classifier"))).isEqualTo("ml-service");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent"))).isEqualTo("order");
    }

    @Test
    void aLowConfidenceAndAnUnmappedClassKeepWhatTheModelSaid() {
        run(turn -> {
            turn.intentRouting(fromModel(IntentFallbackReason.LOW_CONFIDENCE, QueryIntent.POLICY, 0.4,
                    com.shoplab.chat.domain.model.enums.ModelIntentClass.POLITICA));
            return answer();
        });
        SpanData lowConfidence = span("chat-turn");
        assertThat(attr(lowConfidence, LangfuseAttributes.traceMetadata("intent_fallback")))
                .isEqualTo("low_confidence");
        assertThat(attr(lowConfidence, LangfuseAttributes.traceMetadata("intent_predicted"))).isEqualTo("politica");
        exporter.reset();

        run(turn -> {
            turn.intentRouting(fromModel(IntentFallbackReason.UNMAPPED_CLASS, QueryIntent.POLICY, 0.95,
                    com.shoplab.chat.domain.model.enums.ModelIntentClass.ESCALADO));
            return answer();
        });
        SpanData unmapped = span("chat-turn");
        assertThat(attr(unmapped, LangfuseAttributes.traceMetadata("intent_fallback"))).isEqualTo("unmapped_class");
        assertThat(attr(unmapped, LangfuseAttributes.traceMetadata("intent_predicted"))).isEqualTo("escalado");
        assertThat(attr(unmapped, LangfuseAttributes.traceMetadata("intent_model_version"))).isEqualTo("3");
    }

    @Test
    void aTimeoutOrAnErrorLeavesTheModelAttributesOut() {
        run(turn -> {
            turn.intentRouting(new IntentClassification(QueryIntent.POLICY, 0.0, "unknown",
                    IntentFallbackReason.ERROR, IntentFilterHints.empty()));
            return answer();
        });

        SpanData root = span("chat-turn");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_model_version"))).isNull();
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_predicted"))).isNull();
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_fallback"))).isEqualTo("error");
    }

    @Test
    void theRulesClassifierTraceIsTheOneOfBeforeLab121() {
        run(turn -> {
            turn.intentRouting(new IntentClassification(QueryIntent.PRODUCT, 0.85, "rule-based-v1",
                    IntentFallbackReason.NONE, IntentFilterHints.empty()));
            return answer();
        });

        SpanData root = span("chat-turn");
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_model_version"))).isNull();
        assertThat(attr(root, LangfuseAttributes.traceMetadata("intent_predicted"))).isNull();
    }
}
