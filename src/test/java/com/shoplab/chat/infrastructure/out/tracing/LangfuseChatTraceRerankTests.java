package com.shoplab.chat.infrastructure.out.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.TurnTrace;
import com.shoplab.chat.config.TracingProperties;
import com.shoplab.chat.domain.model.ChatEvent;
import com.shoplab.chat.domain.model.ChatEvent.DoneEvent;
import com.shoplab.chat.domain.model.ChatEvent.TokenEvent;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RerankOutcome;
import com.shoplab.chat.domain.model.RetrievalTrace;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.RerankFallbackReason;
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

/** The additive attributes of the reranking step on the {@code retrieval} span (specs/LAB-38, US4). */
class LangfuseChatTraceRerankTests {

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
        StepVerifier.create(trace.traceTurn(new StreamChatCommand("plazo del boleto", "req-38"), turn))
                .thenConsumeWhile(event -> true).verifyComplete();
    }

    private SpanData retrievalSpan() {
        return exporter.getFinishedSpanItems().stream().filter(item -> item.getName().equals("retrieval"))
                .findFirst().orElseThrow(() -> new AssertionError("no retrieval span"));
    }

    private static String attr(SpanData span, String name) {
        return span.getAttributes().get(LangfuseAttributes.observationMetadata(name));
    }

    private static Flux<ChatEvent> answer() {
        return Flux.just(new TokenEvent("Vence en 3 días."), new DoneEvent(1));
    }

    private static RetrievalTrace retrieval() {
        return new RetrievalTrace("plazo del boleto", 20,
                List.of(new ContextFragment("payments-03.md", "Boleto", "Vencimiento", 1, "Texto.", 0.8)), false);
    }

    @Test
    void aRerankedTurnReportsTheCandidatesAndTheTimeButNeverAText() {
        run(turn -> {
            turn.rerank(new RerankOutcome(List.of(), null, 20, Duration.ofMillis(310)));
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        SpanData span = retrievalSpan();
        assertThat(attr(span, "rerank_applied")).isEqualTo("true");
        assertThat(attr(span, "rerank_candidates")).isEqualTo("20");
        assertThat(attr(span, "rerank_millis")).isEqualTo("310");
        assertThat(attr(span, "rerank_fallback")).isNull();
    }

    @Test
    void aFallbackNamesItsReason() {
        run(turn -> {
            turn.rerank(new RerankOutcome(List.of(), RerankFallbackReason.TIMEOUT, 20, Duration.ofMillis(2000)));
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        SpanData span = retrievalSpan();
        assertThat(attr(span, "rerank_applied")).isEqualTo("false");
        assertThat(attr(span, "rerank_fallback")).isEqualTo("timeout");
    }

    @Test
    void aTurnThatNeverRerankedLeavesTheSpanAsItWas() {
        run(turn -> {
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        SpanData span = retrievalSpan();
        assertThat(attr(span, "rerank_applied")).isNull();
        assertThat(attr(span, "rerank_candidates")).isNull();
        assertThat(attr(span, "rerank_millis")).isNull();
        assertThat(attr(span, "rerank_fallback")).isNull();
    }
}
