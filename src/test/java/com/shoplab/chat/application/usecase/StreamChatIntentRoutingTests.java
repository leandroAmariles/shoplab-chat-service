package com.shoplab.chat.application.usecase;

import static com.shoplab.chat.support.SmallTalkTestSupport.smallTalk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.application.port.out.TurnTrace;
import com.shoplab.chat.config.ChatProperties;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.domain.model.ChatEvent;
import com.shoplab.chat.domain.model.ChatEvent.SourcesEvent;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.infrastructure.out.intent.RuleBasedIntentClassifier;
import com.shoplab.chat.infrastructure.out.tracing.NoOpChatTrace;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The chat routed by the intent of the message (specs/LAB-36): which source and filters each intent searches, the
 * similarity threshold of each source, the single relaxation inside the same source, the courtesy that is never
 * classified and the switch that restores the flow of before LAB-36.
 */
class StreamChatIntentRoutingTests {

    private static final String ID = "3f1b6c52-8d0e-4c1a-9a53-7b2a0c9d4e11";
    private static final String POLICY_QUESTION = "¿Cuál es el plazo para devolver un producto?";
    private static final String PRODUCT_QUESTION = "busco zapatillas por menos de 200";
    private static final String ORDER_QUESTION = "¿dónde está mi pedido?";

    private final ChatMetricsPort metrics = mock(ChatMetricsPort.class);
    private final KnowledgeContextPort knowledge = mock(KnowledgeContextPort.class);
    private final ConversationMemoryPort memory = mock(ConversationMemoryPort.class);
    private final ChatModelPort model = mock(ChatModelPort.class);
    private final TurnTrace trace = mock(TurnTrace.class);

    {
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of()));
        when(memory.recent(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(memory.saveTurn(any(), any())).thenReturn(Mono.empty());
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));
    }

    private StreamChatUseCase useCase(IntentRoutingProperties routing) {
        return useCase(routing, new RuleBasedIntentClassifier());
    }

    private StreamChatUseCase useCase(IntentRoutingProperties routing, IntentClassifierPort classifier) {
        // A courtesy is answered by the small-talk model: that reply is the turn, with no classification or search.
        SmallTalk courtesies = smallTalk(true, message -> Flux.just("Hola, ¿en qué te ayudo?"));
        ConversationHistory history = new ConversationHistory(memory, new HistoryWindow(), new FollowUpQuery(),
                new MemoryProperties(null, null, null), metrics, courtesies);
        return new StreamChatUseCase(model, knowledge, new ContextSelector(), history, metrics,
                new ChatProperties(4000), new RagProperties(null, null, null, NoContextMode.MODEL, null),
                new NoOpChatTrace(), courtesies, classifier, new IntentFilterMapper(routing), routing);
    }

    private List<ChatEvent> run(StreamChatUseCase useCase, String message) {
        return useCase.stream(new StreamChatCommand(message, "req-1", ID)).collectList().block();
    }

    private static ContextFragment fragment(double score) {
        return new ContextFragment("doc.md", "Title", "Section", 0, "Text of the fragment.", score);
    }

    private RetrievalFilterCriteria capturedFilter(int invocations) {
        ArgumentCaptor<RetrievalFilterCriteria> captor = ArgumentCaptor.forClass(RetrievalFilterCriteria.class);
        verify(knowledge, times(invocations)).retrieve(any(), anyInt(), captor.capture());
        return captor.getValue();
    }

    @Test
    void aPolicyQuestionSearchesTheKnowledgeBaseWithTheTopicOfTheMessage() {
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of(fragment(0.90))));

        List<ChatEvent> events = run(useCase(IntentRoutingProperties.defaults()), POLICY_QUESTION);

        RetrievalFilterCriteria filter = capturedFilter(1);
        assertThat(filter.sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_KNOWLEDGE);
        assertThat(filter.topics()).contains("returns");
        assertThat(events).anyMatch(SourcesEvent.class::isInstance);
        verify(metrics).recordIntentClassification(any(IntentClassification.class));
    }

    @Test
    void aProductSearchReadsOnlyTheCatalogWithThePriceAndCategoryOfTheMessage() {
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of(fragment(0.50))));

        List<ChatEvent> events = run(useCase(IntentRoutingProperties.defaults()), PRODUCT_QUESTION);

        RetrievalFilterCriteria filter = capturedFilter(1);
        assertThat(filter.sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_PRODUCT);
        assertThat(filter.maxPrice()).isEqualByComparingTo(new BigDecimal("200"));
        assertThat(filter.category()).isEqualTo("fashion_shoes");
        assertThat(events).anyMatch(SourcesEvent.class::isInstance);
    }

    @Test
    void theCatalogUsesItsOwnLowerThresholdAndThePoliciesKeepTheCalibratedOne() {
        // 0.50 passes the catalog threshold (0.45) but not the 0.60 of the policies.
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of(fragment(0.50))));

        List<ChatEvent> policy = run(useCase(IntentRoutingProperties.defaults()), POLICY_QUESTION);

        assertThat(policy).noneMatch(SourcesEvent.class::isInstance);
    }

    @Test
    void anOrderQuestionIsAnsweredOnlyFromThePoliciesAndNeverReadsTheCatalog() {
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of(fragment(0.90))));

        run(useCase(IntentRoutingProperties.defaults()), ORDER_QUESTION);

        RetrievalFilterCriteria filter = capturedFilter(1);
        assertThat(filter.sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_KNOWLEDGE);
        assertThat(filter.topics()).containsExactlyInAnyOrderElementsOf(IntentRoutingProperties.DEFAULT_ORDER_TOPICS);
        verify(knowledge, never()).retrieve(any(), anyInt(),
                eq(RetrievalFilterCriteria.defaultProduct()));
    }

    @Test
    void aFilterWithNoUsefulFragmentsIsRelaxedOnceInsideTheSameSource() {
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of(fragment(0.90))));

        run(useCase(IntentRoutingProperties.defaults()), POLICY_QUESTION);

        verify(knowledge, times(1)).retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class));
        verify(knowledge, times(1)).retrieve(any(), anyInt());
        verify(metrics).recordIntentFilterRelaxation(QueryIntent.POLICY, true);
    }

    @Test
    void whenTheRelaxedSearchFindsNothingEitherItIsCountedAsExhaustedAndNothingMoreIsTried() {
        run(useCase(IntentRoutingProperties.defaults()), POLICY_QUESTION);

        verify(knowledge, times(1)).retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class));
        verify(knowledge, times(1)).retrieve(any(), anyInt());
        verify(metrics).recordIntentFilterRelaxation(QueryIntent.POLICY, false);
    }

    @Test
    void anInferredCategoryIsRelaxedToTheWholeCatalogButNeverToThePolicies() {
        run(useCase(IntentRoutingProperties.defaults()), "busco zapatillas");

        ArgumentCaptor<RetrievalFilterCriteria> captor = ArgumentCaptor.forClass(RetrievalFilterCriteria.class);
        verify(knowledge, times(2)).retrieve(any(), anyInt(), captor.capture());
        assertThat(captor.getAllValues()).extracting(RetrievalFilterCriteria::sourceType)
                .containsOnly(RetrievalFilterCriteria.SOURCE_PRODUCT);
        assertThat(captor.getAllValues().get(1).hasSecondaryFilters()).isFalse();
        verify(knowledge, never()).retrieve(any(), anyInt());
    }

    @Test
    void explicitPriceFiltersAreNotRelaxedByDefault() {
        run(useCase(IntentRoutingProperties.defaults()), PRODUCT_QUESTION);

        verify(knowledge, times(1)).retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class));
        verify(metrics, never()).recordIntentFilterRelaxation(any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void explicitPriceFiltersAreRelaxedWhenTheOperatorAllowsIt() {
        IntentRoutingProperties routing = new IntentRoutingProperties(true, null, null, null, true, true, true, true,
                null);

        run(useCase(routing), PRODUCT_QUESTION);

        verify(knowledge, times(2)).retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class));
    }

    @Test
    void aCourtesyIsNeverClassifiedNorSearched() {
        IntentClassifierPort classifier = mock(IntentClassifierPort.class);

        useCase(IntentRoutingProperties.defaults(), classifier).stream(
                new StreamChatCommand("hola", "req-1", ID)).collectList().block();

        verifyNoInteractions(classifier, knowledge);
    }

    @Test
    void withTheRoutingDisabledTheFlowIsTheOneOfBeforeLab36() {
        IntentClassifierPort classifier = mock(IntentClassifierPort.class);
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of(fragment(0.90))));

        List<ChatEvent> events = run(useCase(IntentRoutingProperties.disabled(), classifier), PRODUCT_QUESTION);

        verifyNoInteractions(classifier);
        verify(knowledge).retrieve(PRODUCT_QUESTION, 4);
        verify(knowledge, never()).retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class));
        assertThat(events).anyMatch(SourcesEvent.class::isInstance);
    }

    @Test
    void aChangeOfIntentDoesNotCarryTheEarlierPolicyQuestionIntoTheCatalogSearch() {
        when(memory.recent(any(), anyInt()))
                .thenReturn(Mono.just(List.of(new ConversationTurn(POLICY_QUESTION, "Treinta días."))));

        run(useCase(IntentRoutingProperties.defaults()), PRODUCT_QUESTION);

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(knowledge).retrieve(text.capture(), anyInt(), any(RetrievalFilterCriteria.class));
        assertThat(text.getValue()).isEqualTo(PRODUCT_QUESTION);
    }

    @Test
    void aShortFollowUpKeepsTheIntentAndTheContextOfThePreviousQuestion() {
        String previous = "busco zapatillas para lluvia";
        when(memory.recent(any(), anyInt()))
                .thenReturn(Mono.just(List.of(new ConversationTurn(previous, "Estas zapatillas."))));

        run(useCase(IntentRoutingProperties.defaults()), "¿y en stock?");

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<RetrievalFilterCriteria> filter = ArgumentCaptor.forClass(RetrievalFilterCriteria.class);
        verify(knowledge, times(1)).retrieve(text.capture(), anyInt(), filter.capture());
        assertThat(text.getValue()).isEqualTo(previous + "\n¿y en stock?");
        assertThat(filter.getValue().sourceType()).isEqualTo(RetrievalFilterCriteria.SOURCE_PRODUCT);
        assertThat(filter.getValue().inStock()).isTrue();
    }

    @Test
    void aMatchedIntentIsCountedAndReportedToTheTraceWithoutTheMessage() {
        ConversationHistory history = new ConversationHistory(memory, new HistoryWindow(), new FollowUpQuery(),
                new MemoryProperties(null, null, null), metrics, smallTalk());
        IntentRoutingProperties routing = IntentRoutingProperties.defaults();
        StreamChatUseCase useCase = new StreamChatUseCase(model, knowledge, new ContextSelector(), history, metrics,
                new ChatProperties(4000), new RagProperties(null, null, null, NoContextMode.MODEL, null),
                (command, turn) -> turn.apply(trace), smallTalk(), new RuleBasedIntentClassifier(),
                new IntentFilterMapper(routing), routing);

        run(useCase, PRODUCT_QUESTION);

        ArgumentCaptor<IntentClassification> counted = ArgumentCaptor.forClass(IntentClassification.class);
        verify(metrics).recordIntentClassification(counted.capture());
        assertThat(counted.getValue().intent()).isEqualTo(QueryIntent.PRODUCT);
        assertThat(counted.getValue().fallbackReason()).isEqualTo(IntentFallbackReason.NONE);
        verify(trace).intentRouting(counted.getValue());
        verify(trace).retrievalFilter(RetrievalFilterCriteria.SOURCE_PRODUCT, true, false);
    }
}
