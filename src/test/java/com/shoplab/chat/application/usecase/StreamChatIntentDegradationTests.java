package com.shoplab.chat.application.usecase;

import static com.shoplab.chat.support.SmallTalkTestSupport.smallTalk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.ChatModelPort;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.IntentClassifierException;
import com.shoplab.chat.application.port.out.IntentClassifierException.Kind;
import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.config.ChatProperties;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.domain.model.ChatEvent;
import com.shoplab.chat.domain.model.ChatEvent.ErrorEvent;
import com.shoplab.chat.domain.model.ChatEvent.TokenEvent;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.infrastructure.out.tracing.NoOpChatTrace;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The turn never fails because the model classifier did (specs/LAB-121, US3): any failure or a wait over the limit is
 * answered with the search without a filter, counted, and logged with its kind and nothing of the customer's text.
 */
class StreamChatIntentDegradationTests {

    private static final String ID = "3f1b6c52-8d0e-4c1a-9a53-7b2a0c9d4e11";
    private static final String SECRET_MESSAGE = "mi tarjeta es 4111 1111 1111 1111, ¿puedo devolver?";

    private final ChatMetricsPort metrics = mock(ChatMetricsPort.class);
    private final KnowledgeContextPort knowledge = mock(KnowledgeContextPort.class);
    private final ConversationMemoryPort memory = mock(ConversationMemoryPort.class);
    private final ChatModelPort model = mock(ChatModelPort.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(StreamChatUseCase.class);

    {
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of()));
        when(memory.recent(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(memory.saveTurn(any(), any())).thenReturn(Mono.empty());
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("respuesta"));
    }

    @BeforeEach
    void attach() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(logs);
    }

    private static IntentClassifierPort failing(Mono<List<IntentClassification>> outcome) {
        return new IntentClassifierPort() {
            @Override
            public Mono<IntentClassification> classify(IntentClassificationRequest request) {
                return outcome.map(results -> results.get(0));
            }

            @Override
            public Mono<List<IntentClassification>> classifyAll(List<IntentClassificationRequest> requests) {
                return outcome;
            }

            @Override
            public boolean resolvesPreviousIntent() {
                return true;
            }
        };
    }

    private List<ChatEvent> run(IntentClassifierPort classifier, Duration timeout) {
        IntentRoutingProperties routing = new IntentRoutingProperties(true, 0.60, 0.45, timeout, true, true, true,
                false, List.of(), com.shoplab.chat.domain.model.enums.ClassifierProvider.MODEL,
                "http://ml-service:8000", null, null);
        SmallTalk courtesies = smallTalk(true, message -> Flux.just("Hola"));
        ConversationHistory history = new ConversationHistory(memory, new HistoryWindow(), new FollowUpQuery(),
                new MemoryProperties(null, null, null), metrics, courtesies);
        StreamChatUseCase useCase = new StreamChatUseCase(model, knowledge, new ContextSelector(), history, metrics,
                new ChatProperties(4000), new RagProperties(null, null, null, NoContextMode.MODEL, null),
                new NoOpChatTrace(), courtesies, classifier, new IntentFilterMapper(routing), routing);
        return useCase.stream(new StreamChatCommand(SECRET_MESSAGE, "req-1", ID)).collectList().block();
    }

    private IntentClassification counted() {
        ArgumentCaptor<IntentClassification> captor = ArgumentCaptor.forClass(IntentClassification.class);
        verify(metrics).recordIntentClassification(captor.capture());
        return captor.getValue();
    }

    private void assertAnsweredWithoutFilter(List<ChatEvent> events) {
        assertThat(events).anyMatch(TokenEvent.class::isInstance).noneMatch(ErrorEvent.class::isInstance);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(knowledge).retrieve(text.capture(), anyInt());
        assertThat(text.getValue()).isEqualTo(SECRET_MESSAGE);
    }

    @Test
    void aServiceThatIsNotReadyDegradesToTheKnowledgeSearchAndTheTurnIsAnswered() {
        List<ChatEvent> events = run(failing(Mono.error(new IntentClassifierException(Kind.NOT_READY, "status 503"))),
                Duration.ofMillis(200));

        assertAnsweredWithoutFilter(events);
        assertThat(counted().fallbackReason()).isEqualTo(IntentFallbackReason.ERROR);
    }

    @Test
    void aWaitOverTheLimitDegradesAsATimeout() {
        List<ChatEvent> events = run(failing(Mono.<List<IntentClassification>>never()), Duration.ofMillis(50));

        assertAnsweredWithoutFilter(events);
        assertThat(counted().fallbackReason()).isEqualTo(IntentFallbackReason.TIMEOUT);
    }

    @Test
    void aTimeoutErrorFromTheClientDegradesAsATimeoutToo() {
        run(failing(Mono.error(new TimeoutException("slow"))), Duration.ofMillis(200));

        assertThat(counted().fallbackReason()).isEqualTo(IntentFallbackReason.TIMEOUT);
    }

    @Test
    void anEmptyAnswerDegradesAsAnError() {
        List<ChatEvent> events = run(failing(Mono.empty()), Duration.ofMillis(200));

        assertAnsweredWithoutFilter(events);
        assertThat(counted().fallbackReason()).isEqualTo(IntentFallbackReason.ERROR);
    }

    @Test
    void theLogNamesTheKindAndNeverTheMessageOfTheCustomer() {
        run(failing(Mono.error(new IntentClassifierException(Kind.INVALID_RESPONSE, "no body"))),
                Duration.ofMillis(200));

        List<ILoggingEvent> warnings = logs.list.stream().filter(event -> event.getLevel() == Level.WARN).toList();
        assertThat(warnings).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .contains("kind=invalid_response").contains("reason=ERROR"));
        assertThat(logs.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
                .doesNotContain("4111").doesNotContain("tarjeta"));
    }

    @Test
    void theCallsToTheClassifierAreCountedByResult() {
        run(failing(Mono.error(new IntentClassifierException(Kind.NOT_READY, "status 503"))), Duration.ofMillis(200));
        verify(metrics).recordIntentClassifierCall("not_ready");
    }

    @Test
    void aWaitOverTheLimitIsCountedAsATimeout() {
        run(failing(Mono.<List<IntentClassification>>never()), Duration.ofMillis(50));
        verify(metrics).recordIntentClassifierCall("timeout");
    }

    @Test
    void anAnswerIsCountedAsOk() {
        IntentClassification answer = new IntentClassification(com.shoplab.chat.domain.model.enums.QueryIntent.POLICY,
                0.9, "ml-service", IntentFallbackReason.NONE,
                com.shoplab.chat.domain.model.IntentFilterHints.empty());

        run(failing(Mono.just(List.of(answer))), Duration.ofMillis(200));

        verify(metrics).recordIntentClassifierCall("ok");
    }
}
