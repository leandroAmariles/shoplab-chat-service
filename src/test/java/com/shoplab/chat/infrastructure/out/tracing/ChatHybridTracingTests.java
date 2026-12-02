package com.shoplab.chat.infrastructure.out.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.TurnTrace;
import com.shoplab.chat.config.TracingProperties;
import com.shoplab.chat.domain.model.ChatEvent;
import com.shoplab.chat.domain.model.ChatEvent.DoneEvent;
import com.shoplab.chat.domain.model.ChatEvent.TokenEvent;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievalTrace;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.SearchMode;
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

/** The additive attributes of the hybrid search on the {@code retrieval} span (specs/LAB-35). */
class ChatHybridTracingTests {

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
        StepVerifier.create(trace.traceTurn(new StreamChatCommand("plazo del boleto", "req-35"), turn))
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
        return new RetrievalTrace("plazo del boleto", 3,
                List.of(new ContextFragment("payments-03.md", "Boleto", "Vencimiento", 1, "Texto.", 0.8)), false);
    }

    @Test
    void aHybridSearchReportsTheModeTheDegradationAndTheCandidatesOfEachBranch() {
        run(turn -> {
            turn.retrievalMode(SearchMode.HYBRID, true, 0, 5);
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        SpanData span = retrievalSpan();
        assertThat(attr(span, "retrieval_mode")).isEqualTo("hybrid");
        assertThat(attr(span, "retrieval_degraded")).isEqualTo("true");
        assertThat(attr(span, "retrieval_vector_candidates")).isEqualTo("0");
        assertThat(attr(span, "retrieval_lexical_candidates")).isEqualTo("5");
    }

    @Test
    void aTurnThatNeverToldTheModeLeavesTheSpanAsItWasBeforeTheHybridSearch() {
        run(turn -> {
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        SpanData span = retrievalSpan();
        assertThat(attr(span, "retrieval_mode")).isNull();
        assertThat(attr(span, "retrieval_degraded")).isNull();
        assertThat(attr(span, "retrieval_vector_candidates")).isNull();
        assertThat(attr(span, "retrieval_lexical_candidates")).isNull();
        assertThat(attr(span, "candidates")).isEqualTo("3");
    }

    @Test
    void aVectorModeIsNotReportedEvenIfTheUseCaseTellsIt() {
        run(turn -> {
            turn.retrievalMode(SearchMode.VECTOR, false, 0, 0);
            turn.retrieval(retrieval(), Duration.ofMillis(10));
            return answer();
        });

        assertThat(attr(retrievalSpan(), "retrieval_mode")).isNull();
    }
}
