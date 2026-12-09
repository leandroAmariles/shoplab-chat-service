package com.shoplab.chat.application.usecase;

import static com.shoplab.chat.support.SmallTalkTestSupport.smallTalk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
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
import com.shoplab.chat.domain.model.ChatEvent.ErrorEvent;
import com.shoplab.chat.domain.model.ChatEvent.TokenEvent;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.ClassifierProvider;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.infrastructure.out.tracing.NoOpChatTrace;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Whether the prediction is used depends on its confidence against the threshold of the classifier in service
 * (specs/LAB-121, US2): at or above it the turn is filtered, below it the turn is searched without a filter and
 * answered as usual, and the previous question is judged with the same threshold.
 */
class StreamChatIntentThresholdTests {

    private static final String ID = "3f1b6c52-8d0e-4c1a-9a53-7b2a0c9d4e11";
    private static final String QUESTION = "¿cuál es el plazo para devolver un producto?";
    private static final double MODEL_THRESHOLD = 0.70;

    private final ChatMetricsPort metrics = mock(ChatMetricsPort.class);
    private final KnowledgeContextPort knowledge = mock(KnowledgeContextPort.class);
    private final ConversationMemoryPort memory = mock(ConversationMemoryPort.class);
    private final ChatModelPort model = mock(ChatModelPort.class);

    {
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of()));
        when(memory.recent(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(memory.saveTurn(any(), any())).thenReturn(Mono.empty());
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("respuesta"));
    }

    private static IntentRoutingProperties routing() {
        return new IntentRoutingProperties(true, 0.60, 0.45, Duration.ofMillis(200), true, true, true, false,
                List.of(), ClassifierProvider.MODEL, "http://ml-service:8000", MODEL_THRESHOLD, null);
    }

    /** A model-like classifier that answers the intent and previous intent it was built with. */
    private static IntentClassifierPort classifier(double confidence, QueryIntent previous,
            List<IntentClassificationRequest> seen) {
        return new IntentClassifierPort() {
            @Override
            public Mono<IntentClassification> classify(IntentClassificationRequest request) {
                seen.add(request);
                return Mono.just(new IntentClassification(QueryIntent.POLICY, confidence, "ml-service",
                        IntentFallbackReason.NONE,
                        new IntentFilterHints(List.of("returns"), "policy", null, null, null, null), "3", null,
                        previous, null));
            }

            @Override
            public boolean resolvesPreviousIntent() {
                return false;
            }
        };
    }

    private StreamChatUseCase useCase(IntentClassifierPort classifier) {
        IntentRoutingProperties routing = routing();
        SmallTalk courtesies = smallTalk(true, message -> Flux.just("Hola"));
        ConversationHistory history = new ConversationHistory(memory, new HistoryWindow(), new FollowUpQuery(),
                new MemoryProperties(null, null, null), metrics, courtesies);
        return new StreamChatUseCase(model, knowledge, new ContextSelector(), history, metrics,
                new ChatProperties(4000), new RagProperties(null, null, null, NoContextMode.MODEL, null),
                new NoOpChatTrace(), courtesies, classifier, new IntentFilterMapper(routing), routing);
    }

    private List<ChatEvent> run(StreamChatUseCase useCase, String message) {
        return useCase.stream(new StreamChatCommand(message, "req-1", ID)).collectList().block();
    }

    private List<RetrievalFilterCriteria> filtersUsed() {
        List<RetrievalFilterCriteria> filters = new ArrayList<>();
        mockingDetails(knowledge).getInvocations().stream()
                .filter(invocation -> "retrieve".equals(invocation.getMethod().getName()))
                .forEach(invocation -> filters.add(invocation.getRawArguments().length == 3
                        ? invocation.<RetrievalFilterCriteria>getArgument(2)
                        : RetrievalFilterCriteria.defaultKnowledge()));
        return filters;
    }

    @Test
    void aConfidenceAtTheThresholdFiltersTheSearch() {
        run(useCase(classifier(MODEL_THRESHOLD, null, new ArrayList<>())), QUESTION);

        // The first search carries the filter; the empty answer relaxes it once, inside the same source.
        assertThat(filtersUsed().get(0).topics()).containsExactly("returns");
    }

    @Test
    void aConfidenceBelowTheThresholdSearchesWithoutAFilterAndStillAnswers() {
        List<ChatEvent> events = run(useCase(classifier(0.69, null, new ArrayList<>())), QUESTION);

        assertThat(filtersUsed()).singleElement().satisfies(filter ->
                assertThat(filter).isEqualTo(RetrievalFilterCriteria.defaultKnowledge()));
        assertThat(events).anyMatch(TokenEvent.class::isInstance).noneMatch(ErrorEvent.class::isInstance);
    }

    @Test
    void theSharedThresholdIsNotTheOneInForceWhenTheModelHasItsOwn() {
        // 0.65 passes the shared 0.60 but not the 0.70 of the model.
        run(useCase(classifier(0.65, null, new ArrayList<>())), QUESTION);

        assertThat(filtersUsed()).singleElement().satisfies(filter ->
                assertThat(filter).isEqualTo(RetrievalFilterCriteria.defaultKnowledge()));
    }

    @Test
    void thePreviousQuestionIsJudgedWithTheSameThreshold() {
        when(memory.recent(any(), anyInt()))
                .thenReturn(Mono.just(List.of(new ConversationTurn("busco zapatillas", "Estas."))));
        List<IntentClassificationRequest> seen = new ArrayList<>();
        // 0.65 would be confident with the shared threshold (0.60) and is not with the model's (0.70).
        IntentClassifierPort classifier = classifier(0.65, null, seen);

        run(useCase(classifier), QUESTION);

        // The question before and the message are both below the threshold: the earlier questions stay in the search.
        assertThat(seen).hasSize(2);
        assertThat(mockingDetails(knowledge).getInvocations().stream()
                .filter(invocation -> "retrieve".equals(invocation.getMethod().getName()))
                .map(invocation -> invocation.<String>getArgument(0)).toList())
                .singleElement().isEqualTo("busco zapatillas\n" + QUESTION);
    }
}
