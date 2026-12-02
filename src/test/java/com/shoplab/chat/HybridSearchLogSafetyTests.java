package com.shoplab.chat;

import static com.shoplab.chat.support.SmallTalkTestSupport.smallTalk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shoplab.chat.application.port.out.ChatModelPort;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.application.usecase.ContextSelector;
import com.shoplab.chat.application.usecase.ConversationHistory;
import com.shoplab.chat.application.usecase.FollowUpQuery;
import com.shoplab.chat.application.usecase.HistoryWindow;
import com.shoplab.chat.application.usecase.IntentFilterMapper;
import com.shoplab.chat.application.usecase.SmallTalk;
import com.shoplab.chat.application.usecase.StreamChatUseCase;
import com.shoplab.chat.config.ChatProperties;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.enums.SearchMode;
import com.shoplab.chat.infrastructure.out.intent.RuleBasedIntentClassifier;
import com.shoplab.chat.infrastructure.out.metrics.MicrometerChatMetrics;
import com.shoplab.chat.infrastructure.out.tracing.NoOpChatTrace;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** SC-007: a turn answered from a degraded hybrid search leaves neither the message nor its terms in logs or metrics. */
@ExtendWith(OutputCaptureExtension.class)
class HybridSearchLogSafetyTests {

    private static final String ID = "3f1b6c52-8d0e-4c1a-9a53-7b2a0c9d4e11";
    private static final String SENTINEL = "zxqv-centinela-4711 plazo para devolver un producto";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final KnowledgeContextPort knowledge = mock(KnowledgeContextPort.class);
    private final ConversationMemoryPort memory = mock(ConversationMemoryPort.class);
    private final ChatModelPort model = mock(ChatModelPort.class);

    private void degradedTurn() {
        ContextFragment fragment = new ContextFragment("returns-01.md", "Devoluciones", "Plazos", 0,
                "El plazo es de 7 días corridos.", 0.0);
        when(knowledge.retrieveContext(any(), anyInt(), any(), any())).thenReturn(Mono.just(
                new RetrievedContext(List.of(fragment), SearchMode.HYBRID, true, 0, 1)));
        when(memory.recent(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(memory.saveTurn(any(), any())).thenReturn(Mono.empty());
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));
        IntentRoutingProperties routing = IntentRoutingProperties.defaults();
        SmallTalk courtesies = smallTalk(true, message -> Flux.just("Hola"));
        MicrometerChatMetrics metrics = new MicrometerChatMetrics(registry);
        ConversationHistory history = new ConversationHistory(memory, new HistoryWindow(), new FollowUpQuery(),
                new MemoryProperties(null, null, null), metrics, courtesies);
        StreamChatUseCase useCase = new StreamChatUseCase(model, knowledge, new ContextSelector(), history, metrics,
                new ChatProperties(4000),
                new RagProperties(null, null, null, NoContextMode.MODEL, null, SearchMode.HYBRID),
                new NoOpChatTrace(), courtesies, new RuleBasedIntentClassifier(), new IntentFilterMapper(routing),
                routing);
        useCase.stream(new StreamChatCommand(SENTINEL, "req-7", ID)).collectList().block();
    }

    @Test
    void theLogsOfADegradedHybridTurnNeverHoldTheMessage(CapturedOutput output) {
        degradedTurn();

        assertThat(output.getAll()).contains("Chat request received")
                .doesNotContain("zxqv").doesNotContain("centinela").doesNotContain("4711");
    }

    @Test
    void theMetricsOfADegradedHybridTurnNeverHoldTheMessage() {
        degradedTurn();

        String everything = registry.getMeters().stream().map(Meter::getId)
                .map(id -> id.getName() + id.getTags()).reduce("", String::concat);

        assertThat(everything).contains("shoplab.chat.retrieval.search").contains("hybrid")
                .doesNotContain("zxqv").doesNotContain("centinela").doesNotContain("4711");
    }
}
