package com.shoplab.chat.application.usecase;

import static com.shoplab.chat.support.SmallTalkTestSupport.smallTalk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.ChatModelPort;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.config.ChatProperties;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.domain.model.ChatEvent;
import com.shoplab.chat.domain.model.ChatEvent.DoneEvent;
import com.shoplab.chat.domain.model.ChatEvent.ErrorEvent;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.infrastructure.out.intent.RuleBasedIntentClassifier;
import com.shoplab.chat.infrastructure.out.tracing.NoOpChatTrace;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * A classifier that fails, is slow or is not sure never fails the turn: it ends as the safe search of the knowledge
 * base without secondary filters, the flow of before LAB-36 (specs/LAB-36, FR-005).
 */
@ExtendWith(OutputCaptureExtension.class)
class StreamChatIntentFallbackTests {

    private static final String PRODUCT_QUESTION = "busco zapatillas por menos de 200";

    private final ChatMetricsPort metrics = mock(ChatMetricsPort.class);
    private final KnowledgeContextPort knowledge = mock(KnowledgeContextPort.class);
    private final ConversationMemoryPort memory = mock(ConversationMemoryPort.class);
    private final ChatModelPort model = mock(ChatModelPort.class);

    {
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(memory.recent(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));
    }

    private List<ChatEvent> run(IntentClassifierPort classifier, IntentRoutingProperties routing, String message) {
        ConversationHistory history = new ConversationHistory(memory, new HistoryWindow(), new FollowUpQuery(),
                new MemoryProperties(null, null, null), metrics, smallTalk());
        StreamChatUseCase useCase = new StreamChatUseCase(model, knowledge, new ContextSelector(), history, metrics,
                new ChatProperties(4000), new RagProperties(null, null, null, NoContextMode.MODEL, null),
                new NoOpChatTrace(), smallTalk(), classifier, new IntentFilterMapper(routing), routing);
        return useCase.stream(new StreamChatCommand(message, "req-1")).collectList().block(Duration.ofSeconds(5));
    }

    private IntentClassification countedClassification() {
        ArgumentCaptor<IntentClassification> counted = ArgumentCaptor.forClass(IntentClassification.class);
        verify(metrics).recordIntentClassification(counted.capture());
        return counted.getValue();
    }

    @Test
    void aClassifierThatFailsFallsBackToTheKnowledgeBaseWithoutAnErrorEvent() {
        IntentClassifierPort failing = request -> Mono.error(new IllegalStateException("classifier down"));

        List<ChatEvent> events = run(failing, IntentRoutingProperties.defaults(), PRODUCT_QUESTION);

        assertThat(events).noneMatch(ErrorEvent.class::isInstance).last().isInstanceOf(DoneEvent.class);
        verify(knowledge).retrieve(PRODUCT_QUESTION, 4);
        verify(knowledge, never()).retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class));
        assertThat(countedClassification().fallbackReason()).isEqualTo(IntentFallbackReason.ERROR);
    }

    @Test
    void aClassifierThatDoesNotAnswerInTimeFallsBackWithTheTimeoutReason() {
        IntentClassifierPort slow = request -> Mono.never();
        IntentRoutingProperties routing = new IntentRoutingProperties(true, null, null, Duration.ofMillis(50), null,
                null, null, null, null);

        List<ChatEvent> events = run(slow, routing, PRODUCT_QUESTION);

        assertThat(events).noneMatch(ErrorEvent.class::isInstance).last().isInstanceOf(DoneEvent.class);
        verify(knowledge).retrieve(PRODUCT_QUESTION, 4);
        assertThat(countedClassification().fallbackReason()).isEqualTo(IntentFallbackReason.TIMEOUT);
    }

    @Test
    void aClassifierThatAnswersNothingFallsBackAsAnError() {
        IntentClassifierPort empty = request -> Mono.empty();

        run(empty, IntentRoutingProperties.defaults(), PRODUCT_QUESTION);

        verify(knowledge).retrieve(PRODUCT_QUESTION, 4);
        assertThat(countedClassification().fallbackReason()).isEqualTo(IntentFallbackReason.ERROR);
    }

    @Test
    void aMessageTheClassifierIsNotSureAboutSearchesTheKnowledgeBaseWithoutFilters() {
        run(new RuleBasedIntentClassifier(), IntentRoutingProperties.defaults(), "qué onda con todo esto");

        verify(knowledge).retrieve("qué onda con todo esto", 4);
        verify(knowledge, never()).retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class));
        assertThat(countedClassification().fallbackReason()).isEqualTo(IntentFallbackReason.LOW_CONFIDENCE);
    }

    @Test
    void theFallbackLogsTheClassOfTheFailureButNeverTheTextOfTheMessage(CapturedOutput output) {
        IntentClassifierPort failing = request -> Mono.error(new IllegalStateException(request.message()));

        run(failing, IntentRoutingProperties.defaults(), PRODUCT_QUESTION);

        assertThat(output.getAll()).contains("IllegalStateException").doesNotContain(PRODUCT_QUESTION);
    }
}
