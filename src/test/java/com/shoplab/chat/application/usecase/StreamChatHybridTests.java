package com.shoplab.chat.application.usecase;

import static com.shoplab.chat.support.SmallTalkTestSupport.smallTalk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.ChatModelPort;
import com.shoplab.chat.application.port.out.ChatTracePort;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.application.port.out.TurnTrace;
import com.shoplab.chat.config.ChatProperties;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.domain.model.ChatEvent;
import com.shoplab.chat.domain.model.ChatEvent.DoneEvent;
import com.shoplab.chat.domain.model.ChatEvent.SourcesEvent;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.enums.SearchMode;
import com.shoplab.chat.infrastructure.out.intent.RuleBasedIntentClassifier;
import com.shoplab.chat.infrastructure.out.tracing.NoOpChatTrace;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The chat with the hybrid search turned on by configuration (specs/LAB-35): the mode reaches the initial and the
 * relaxed search, the thresholds keep reading the cosine, and with {@code VECTOR} nothing of the flow changes.
 */
class StreamChatHybridTests {

    private static final String ID = "3f1b6c52-8d0e-4c1a-9a53-7b2a0c9d4e11";
    private static final String POLICY_QUESTION = "¿Cuál es el plazo para devolver un producto?";
    private static final String PRODUCT_QUESTION = "busco zapatillas por menos de 200";

    private final ChatMetricsPort metrics = mock(ChatMetricsPort.class);
    private final KnowledgeContextPort knowledge = mock(KnowledgeContextPort.class);
    private final ConversationMemoryPort memory = mock(ConversationMemoryPort.class);
    private final ChatModelPort model = mock(ChatModelPort.class);

    {
        when(knowledge.retrieveContext(any(), anyInt(), any(), any()))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of())));
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of()));
        when(memory.recent(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(memory.saveTurn(any(), any())).thenReturn(Mono.empty());
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));
    }

    private StreamChatUseCase useCase(SearchMode mode) {
        return useCase(mode, new NoOpChatTrace());
    }

    private StreamChatUseCase useCase(SearchMode mode, ChatTracePort chatTrace) {
        IntentRoutingProperties routing = IntentRoutingProperties.defaults();
        SmallTalk courtesies = smallTalk(true, message -> Flux.just("Hola, ¿en qué te ayudo?"));
        ConversationHistory history = new ConversationHistory(memory, new HistoryWindow(), new FollowUpQuery(),
                new MemoryProperties(null, null, null), metrics, courtesies);
        return new StreamChatUseCase(model, knowledge, new ContextSelector(), history, metrics,
                new ChatProperties(4000), new RagProperties(null, null, null, NoContextMode.MODEL, null, mode),
                chatTrace, courtesies, new RuleBasedIntentClassifier(), new IntentFilterMapper(routing),
                routing);
    }

    private static ChatTracePort tracing(TurnTrace trace) {
        return (command, turn) -> Flux.defer(() -> turn.apply(trace));
    }

    private List<ChatEvent> run(StreamChatUseCase useCase, String message) {
        return useCase.stream(new StreamChatCommand(message, "req-1", ID)).collectList().block();
    }

    private static ContextFragment fragment(double score) {
        return new ContextFragment("doc.md", "Title", "Section", 0, "Text of the fragment.", score);
    }

    private static RetrievedContext hybrid(boolean degraded, ContextFragment... fragments) {
        return new RetrievedContext(List.of(fragments), SearchMode.HYBRID, degraded, 3, fragments.length);
    }

    @Test
    void theHybridModeIsRequestedWithTheFiltersOfTheIntent() {
        when(knowledge.retrieveContext(any(), anyInt(), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(hybrid(false, fragment(0.90))));

        List<ChatEvent> events = run(useCase(SearchMode.HYBRID), POLICY_QUESTION);

        ArgumentCaptor<RetrievalFilterCriteria> filter = ArgumentCaptor.forClass(RetrievalFilterCriteria.class);
        verify(knowledge).retrieveContext(eq(POLICY_QUESTION), anyInt(), filter.capture(), eq(SearchMode.HYBRID));
        assertThat(filter.getValue().sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_KNOWLEDGE);
        assertThat(filter.getValue().topics()).contains("returns");
        verify(knowledge, never()).retrieve(any(), anyInt());
        verify(knowledge, never()).retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class));
        assertThat(events).anyMatch(SourcesEvent.class::isInstance).anyMatch(DoneEvent.class::isInstance);
    }

    @Test
    void theRelaxedSearchOfTheIntentFiltersAlsoUsesTheHybridMode() {
        run(useCase(SearchMode.HYBRID), POLICY_QUESTION);

        verify(knowledge, times(2)).retrieveContext(any(), anyInt(), any(), eq(SearchMode.HYBRID));
        verify(knowledge, never()).retrieve(any(), anyInt());
    }

    @Test
    void theVectorModeNeverAsksForTheHybridSearchAndKeepsTheFlowOfBefore() {
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of(fragment(0.90))));

        List<ChatEvent> events = run(useCase(SearchMode.VECTOR), POLICY_QUESTION);

        verify(knowledge, never()).retrieveContext(any(), anyInt(), any(), any());
        verify(knowledge, times(1)).retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class));
        assertThat(events).anyMatch(SourcesEvent.class::isInstance);
    }

    @Test
    void theDefaultConfigurationIsTheVectorSearch() {
        run(useCase(null), POLICY_QUESTION);

        verify(knowledge, never()).retrieveContext(any(), anyInt(), any(), any());
    }

    @Test
    void everySearchIsCountedWithItsModeAndItsDegradationAndAHybridOneTellsTheTrace() {
        when(knowledge.retrieveContext(any(), anyInt(), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(hybrid(true, fragment(0.0))));
        TurnTrace trace = mock(TurnTrace.class);

        run(useCase(SearchMode.HYBRID, tracing(trace)), POLICY_QUESTION);

        verify(metrics, times(1)).recordRetrievalSearch(SearchMode.HYBRID, true);
        verify(trace, times(1)).retrievalMode(SearchMode.HYBRID, true, 3, 1);
    }

    @Test
    void aVectorSearchIsCountedButNeverTellsTheTraceItsMode() {
        TurnTrace trace = mock(TurnTrace.class);

        run(useCase(SearchMode.VECTOR, tracing(trace)), POLICY_QUESTION);

        verify(metrics, times(2)).recordRetrievalSearch(SearchMode.VECTOR, false);
        verify(trace, never()).retrievalMode(any(), anyBoolean(), anyInt(), anyInt());
    }

    @Test
    void aCourtesyNeverReachesTheRetrieval() {
        run(useCase(SearchMode.HYBRID), "hola");

        verifyNoInteractions(knowledge);
    }

    @Test
    void theCatalogThresholdAndThePolicyThresholdAreAppliedToTheCosineScore() {
        // 0.50 passes the catalog threshold (0.45) but not the 0.60 of the policies.
        when(knowledge.retrieveContext(any(), anyInt(), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(hybrid(false, fragment(0.50))));

        assertThat(run(useCase(SearchMode.HYBRID), PRODUCT_QUESTION)).anyMatch(SourcesEvent.class::isInstance);
        assertThat(run(useCase(SearchMode.HYBRID), POLICY_QUESTION)).noneMatch(SourcesEvent.class::isInstance);
    }

    @Test
    void aDegradedContextIsHandedToTheModelEvenThoughItsFragmentsHaveNoSimilarity() {
        when(knowledge.retrieveContext(any(), anyInt(), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(hybrid(true, fragment(0.0), fragment(0.0))));

        List<ChatEvent> events = run(useCase(SearchMode.HYBRID), POLICY_QUESTION);

        assertThat(events).filteredOn(SourcesEvent.class::isInstance).hasSize(1);
    }

    @Test
    void aCompleteHybridContextWithoutSimilarityIsDiscardedLikeAnyOtherWeakResult() {
        when(knowledge.retrieveContext(any(), anyInt(), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(hybrid(false, fragment(0.0))));

        assertThat(run(useCase(SearchMode.HYBRID), POLICY_QUESTION)).noneMatch(SourcesEvent.class::isInstance);
    }

    @Test
    void aFollowUpWithMemoryIsSearchedWithTheSameResolvedQueryInBothModes() {
        String previous = "busco zapatillas para lluvia";
        when(memory.recent(any(), anyInt()))
                .thenReturn(Mono.just(List.of(new ConversationTurn(previous, "Estas zapatillas."))));
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of(fragment(0.90))));
        when(knowledge.retrieveContext(any(), anyInt(), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(hybrid(false, fragment(0.90))));

        run(useCase(SearchMode.VECTOR), "¿y en stock?");
        run(useCase(SearchMode.HYBRID), "¿y en stock?");

        ArgumentCaptor<String> vectorText = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> hybridText = ArgumentCaptor.forClass(String.class);
        verify(knowledge).retrieve(vectorText.capture(), anyInt(), any(RetrievalFilterCriteria.class));
        verify(knowledge).retrieveContext(hybridText.capture(), anyInt(), any(), eq(SearchMode.HYBRID));
        assertThat(hybridText.getValue()).isEqualTo(vectorText.getValue()).isEqualTo(previous + "\n¿y en stock?");
    }
}
