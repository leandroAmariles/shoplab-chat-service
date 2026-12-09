package com.shoplab.chat.application.usecase;

import static com.shoplab.chat.support.SmallTalkTestSupport.smallTalk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.ChatModelPort;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.application.port.out.QueryRewriterPort;
import com.shoplab.chat.application.port.out.RerankerPort;
import com.shoplab.chat.config.ChatProperties;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.QueryRewriteProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.config.RerankProperties;
import com.shoplab.chat.domain.model.AnswerSource;
import com.shoplab.chat.domain.model.ChatEvent;
import com.shoplab.chat.domain.model.ChatEvent.SourcesEvent;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RerankedCandidate;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.RewrittenQueryResult;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.enums.RerankFallbackReason;
import com.shoplab.chat.domain.model.enums.SearchMode;
import com.shoplab.chat.infrastructure.out.tracing.NoOpChatTrace;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** The turn with the reranking step on and off (specs/LAB-38, US1 and US2). */
class StreamChatRerankTests {

    private static final String QUESTION = "¿Cuánto tarda el reembolso?";

    private ChatModelPort chatModel;
    private KnowledgeContextPort knowledgeContext;
    private RerankerPort reranker;
    private ChatMetricsPort metrics;
    private QueryRewriterPort queryRewriter;
    private ConversationMemoryPort memoryPort;

    @BeforeEach
    void setUp() {
        chatModel = mock(ChatModelPort.class);
        knowledgeContext = mock(KnowledgeContextPort.class);
        reranker = mock(RerankerPort.class);
        metrics = mock(ChatMetricsPort.class);
        queryRewriter = mock(QueryRewriterPort.class);
        memoryPort = mock(ConversationMemoryPort.class);
        when(memoryPort.recent(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(memoryPort.saveTurn(any(), any())).thenReturn(Mono.just("turn"));
        when(chatModel.streamAnswer(any(), any(), any())).thenReturn(Flux.just("Respuesta [1]."));
    }

    private StreamChatUseCase useCase(boolean rerankEnabled, QueryRewriteProperties rewrite) {
        MemoryProperties memoryProps = new MemoryProperties(5, 4000, 1);
        RagProperties rag = new RagProperties(4, 0.5, 8000, NoContextMode.FIXED_MESSAGE, "Sin contexto",
                SearchMode.HYBRID);
        RerankProperties rerankProps = new RerankProperties(rerankEnabled, 20, 3, Duration.ofMillis(300), null);
        SmallTalk smallTalk = smallTalk();
        ConversationHistory history = new ConversationHistory(
                memoryPort, new HistoryWindow(), new FollowUpQuery(), memoryProps, metrics, smallTalk);
        QueryPreparationService preparation = Boolean.TRUE.equals(rewrite.rewriteEnabled())
                ? new QueryPreparationService(queryRewriter, new FollowUpQuery(), rewrite, memoryProps, metrics)
                : null;
        return new StreamChatUseCase(chatModel, knowledgeContext, new ContextSelector(), history, metrics,
                new ChatProperties(4000), rag, new NoOpChatTrace(), smallTalk, null, null,
                IntentRoutingProperties.disabled(), preparation, rewrite,
                new CandidateReranker(reranker, rerankProps, metrics), rerankProps);
    }

    private static List<ContextFragment> pool(int size) {
        return IntStream.range(0, size)
                .mapToObj(index -> new ContextFragment("doc-" + index + ".md", "Doc " + index, "", index,
                        "texto distinto " + index, 0.95 - index * 0.01))
                .toList();
    }

    private static List<String> sourceTitles(List<ChatEvent> events) {
        return events.stream().filter(SourcesEvent.class::isInstance).map(SourcesEvent.class::cast)
                .flatMap(event -> event.sources().stream()).map(AnswerSource::title).toList();
    }

    private List<ChatEvent> run(StreamChatUseCase useCase) {
        return useCase.stream(new StreamChatCommand(QUESTION, "req-38", null)).collectList().block();
    }

    @Test
    void withRerankingTheSearchAsksForThePoolAndTheAnswerGetsTheBestFiveInTheRerankersOrder() {
        when(knowledgeContext.retrieveContext(any(), eq(20), any(), any()))
                .thenReturn(Mono.just(RetrievedContext.vector(pool(20))));
        when(reranker.rerank(eq(QUESTION), any(), eq(3))).thenReturn(Mono.just(List.of(
                new RerankedCandidate(12, 8.0), new RerankedCandidate(3, 5.0), new RerankedCandidate(19, 1.0))));

        List<ChatEvent> events = run(useCase(true, QueryRewriteProperties.disabled()));

        assertThat(sourceTitles(events)).containsExactly("Doc 12", "Doc 3", "Doc 19");
        verify(knowledgeContext).retrieveContext(any(), eq(20), any(), any());
        verify(metrics).recordRerank(any(), eq(null), eq(20), eq(3));
    }

    @Test
    void theRerankerOnlySeesTheCandidatesThatPassedTheSimilarityThreshold() {
        List<ContextFragment> mixed = List.of(
                new ContextFragment("a.md", "A", "", 0, "texto a", 0.9),
                new ContextFragment("b.md", "B", "", 1, "texto b", 0.3),
                new ContextFragment("c.md", "C", "", 2, "texto c", 0.6));
        when(knowledgeContext.retrieveContext(any(), anyInt(), any(), any()))
                .thenReturn(Mono.just(RetrievedContext.vector(mixed)));
        when(reranker.rerank(any(), any(), anyInt())).thenReturn(Mono.just(List.of(
                new RerankedCandidate(1, 2.0), new RerankedCandidate(0, 1.0))));

        List<ChatEvent> events = run(useCase(true, QueryRewriteProperties.disabled()));

        verify(reranker).rerank(eq(QUESTION), eq(List.of(mixed.get(0), mixed.get(2))), eq(2));
        assertThat(sourceTitles(events)).containsExactly("C", "A");
    }

    @Test
    void whenTheRerankerFailsTheAnswerStillComesWithTheFirstFragmentsOfTheSearch() {
        when(knowledgeContext.retrieveContext(any(), anyInt(), any(), any()))
                .thenReturn(Mono.just(RetrievedContext.vector(pool(20))));
        when(reranker.rerank(any(), any(), anyInt())).thenReturn(Mono.error(new IllegalStateException("down")));

        List<ChatEvent> events = run(useCase(true, QueryRewriteProperties.disabled()));

        assertThat(sourceTitles(events)).containsExactly("Doc 0", "Doc 1", "Doc 2");
        assertThat(events).anyMatch(ChatEvent.DoneEvent.class::isInstance);
        verify(metrics).recordRerank(any(), eq(RerankFallbackReason.UNAVAILABLE), eq(20), eq(3));
    }

    @Test
    void aTimeoutAlsoKeepsTheOrderOfTheSearch() {
        when(knowledgeContext.retrieveContext(any(), anyInt(), any(), any()))
                .thenReturn(Mono.just(RetrievedContext.vector(pool(20))));
        when(reranker.rerank(any(), any(), anyInt())).thenReturn(Mono.never());

        List<ChatEvent> events = run(useCase(true, QueryRewriteProperties.disabled()));

        assertThat(sourceTitles(events)).containsExactly("Doc 0", "Doc 1", "Doc 2");
        verify(metrics).recordRerank(any(), eq(RerankFallbackReason.TIMEOUT), eq(20), eq(3));
    }

    @Test
    void withoutRerankingTheTurnIsTheOneOfBeforeAndTheRerankerIsNeverCalled() {
        when(knowledgeContext.retrieveContext(any(), eq(4), any(), any()))
                .thenReturn(Mono.just(RetrievedContext.vector(pool(4))));

        List<ChatEvent> events = run(useCase(false, QueryRewriteProperties.disabled()));

        assertThat(sourceTitles(events)).containsExactly("Doc 0", "Doc 1", "Doc 2", "Doc 3");
        verify(knowledgeContext).retrieveContext(any(), eq(4), any(), any());
        verify(reranker, never()).rerank(any(), any(), anyInt());
        verify(metrics, never()).recordRerank(any(), any(), anyInt(), anyInt());
    }

    @Test
    void whenNothingPassesTheThresholdThereIsNoCallAndTheTurnIsAnAnswerWithoutContext() {
        when(knowledgeContext.retrieveContext(any(), anyInt(), any(), any()))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of(
                        new ContextFragment("a.md", "A", "", 0, "texto", 0.1)))));

        List<ChatEvent> events = run(useCase(true, QueryRewriteProperties.disabled()));

        verify(reranker, never()).rerank(any(), any(), anyInt());
        assertThat(sourceTitles(events)).isEmpty();
    }

    @Test
    void theRerankerIsAskedAboutWhatTheCustomerWroteNotAboutTheRewrittenQueries() {
        QueryRewriteProperties rewrite = new QueryRewriteProperties(true, true, 3, 4, Duration.ofSeconds(2), 60,
                false);
        when(queryRewriter.rewrite(any())).thenReturn(Mono.just(new RewrittenQueryResult(
                "plazo de reembolso de una compra", List.of("devolución del dinero"))));
        when(knowledgeContext.retrieveContext(any(), eq(20), any(), any()))
                .thenReturn(Mono.just(RetrievedContext.vector(pool(6))));
        when(reranker.rerank(any(), any(), anyInt())).thenReturn(Mono.just(List.of(new RerankedCandidate(2, 1.0))));

        run(useCase(true, rewrite));

        verify(reranker).rerank(eq(QUESTION), any(), anyInt());
        verify(reranker, never()).rerank(eq("plazo de reembolso de una compra"), any(), anyInt());
    }
}
