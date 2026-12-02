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
import com.shoplab.chat.application.port.out.SmallTalkModelPort;
import com.shoplab.chat.config.ChatProperties;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.QueryRewriteProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.config.SmallTalkProperties;
import com.shoplab.chat.domain.exception.KnowledgeRetrievalException;
import com.shoplab.chat.domain.model.AnswerSource;
import com.shoplab.chat.domain.model.ChatEvent;
import com.shoplab.chat.domain.model.ChatEvent.SourcesEvent;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.RewrittenQueryResult;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.enums.SearchMode;
import com.shoplab.chat.infrastructure.out.tracing.NoOpChatTrace;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class StreamChatQueryRewriteTest {

    private ChatModelPort chatModel;
    private KnowledgeContextPort knowledgeContext;
    private ConversationMemoryPort memoryPort;
    private QueryRewriterPort queryRewriter;
    private ChatMetricsPort metrics;
    private StreamChatUseCase useCase;

    @BeforeEach
    void setUp() {
        chatModel = mock(ChatModelPort.class);
        knowledgeContext = mock(KnowledgeContextPort.class);
        memoryPort = mock(ConversationMemoryPort.class);
        queryRewriter = mock(QueryRewriterPort.class);
        metrics = mock(ChatMetricsPort.class);

        MemoryProperties memoryProps = new MemoryProperties(5, 4000, 1);
        QueryRewriteProperties rewriteProps = new QueryRewriteProperties(
                true, true, 3, 4, Duration.ofSeconds(2), 60, false);
        RagProperties ragProps = new RagProperties(
                4, 0.5, 8000, NoContextMode.FIXED_MESSAGE, "Sin contexto", SearchMode.HYBRID);

        SmallTalk smallTalk = smallTalk();
        ConversationHistory history = new ConversationHistory(
                memoryPort, new HistoryWindow(), new FollowUpQuery(), memoryProps, metrics, smallTalk);
        QueryPreparationService preparation = new QueryPreparationService(
                queryRewriter, new FollowUpQuery(), rewriteProps, memoryProps, metrics);

        useCase = new StreamChatUseCase(
                chatModel, knowledgeContext, new ContextSelector(), history, metrics,
                new ChatProperties(4000), ragProps, new NoOpChatTrace(), smallTalk,
                null, null, IntentRoutingProperties.disabled(),
                preparation, rewriteProps);

        when(memoryPort.recent(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(memoryPort.saveTurn(any(), any())).thenReturn(Mono.just("turn-2"));
    }

    @Test
    void rewritesFollowUpAndDeduplicatesMultiQuerySourcesWhilePreservingOriginalMessage() {
        String rawConvId = "11111111-1111-1111-1111-111111111111";
        ConversationId convId = new ConversationId(rawConvId);
        when(memoryPort.recent(eq(convId), anyInt())).thenReturn(Mono.just(List.of(
                new ConversationTurn("¿Cuánto tarda el envío?", "3 a 5 días.", List.of("envios.md"), null))));

        when(queryRewriter.rewrite(any())).thenReturn(Mono.just(new RewrittenQueryResult(
                "¿Cuánto tarda el envío internacional?",
                List.of("plazos de entrega al extranjero"))));

        ContextFragment shared = new ContextFragment("envios.md", "Envíos", "Internacional", 1, "Tarda 10 días.", 0.85);
        ContextFragment extra = new ContextFragment("aduanas.md", "Aduanas", "Tasas", 0, "Tasas en destino.", 0.78);

        when(knowledgeContext.retrieveContext(eq("¿Cuánto tarda el envío internacional?"), anyInt(),
                any(), any())).thenReturn(Mono.just(RetrievedContext.vector(List.of(shared))));
        when(knowledgeContext.retrieveContext(eq("plazos de entrega al extranjero"), anyInt(),
                any(), any())).thenReturn(Mono.just(RetrievedContext.vector(List.of(shared, extra))));

        when(chatModel.streamAnswer(any(), any(), any()))
                .thenReturn(Flux.just("El envío tarda 10 días [1]."));

        List<ChatEvent> events = useCase.stream(new StreamChatCommand("¿y si es internacional?", "req-1", rawConvId))
                .collectList()
                .block();

        assertThat(events).isNotNull();
        SourcesEvent sourcesEvent = events.stream()
                .filter(SourcesEvent.class::isInstance)
                .map(SourcesEvent.class::cast)
                .findFirst()
                .orElseThrow();
        assertThat(sourcesEvent.sources()).hasSize(2);
        assertThat(sourcesEvent.sources().stream().map(AnswerSource::title))
                .containsExactlyInAnyOrder("Envíos", "Aduanas");

        verify(chatModel).streamAnswer(eq("¿y si es internacional?"), any(), any());
    }

    @Test
    void continuesWhenOneMultiQueryVariantFailsAndAnotherSucceeds() {
        when(queryRewriter.rewrite(any())).thenReturn(Mono.just(new RewrittenQueryResult(
                "¿plazo devolución?", List.of("devolver producto"))));

        ContextFragment hit = new ContextFragment("devoluciones.md", "Devoluciones", "Plazos", 0, "30 días.", 0.9);
        when(knowledgeContext.retrieveContext(eq("¿plazo devolución?"), anyInt(), any(), any()))
                .thenReturn(Mono.error(new KnowledgeRetrievalException(new RuntimeException("timeout"))));
        when(knowledgeContext.retrieveContext(eq("devolver producto"), anyInt(), any(), any()))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of(hit))));
        when(chatModel.streamAnswer(any(), any(), any()))
                .thenReturn(Flux.just("Tienes 30 días [1]."));

        StepVerifier.create(useCase.stream(new StreamChatCommand("¿plazo devolución?", "req-2", null)))
                .expectNextMatches(SourcesEvent.class::isInstance)
                .expectNextMatches(ChatEvent.TokenEvent.class::isInstance)
                .expectNextMatches(ChatEvent.DoneEvent.class::isInstance)
                .verifyComplete();

        verify(metrics).recordMultiQueryFusion(1, 1, 1);
    }

    @Test
    void smallTalkSkipsQueryRewriterAndRetrieval() {
        SmallTalkModelPort smallTalkModel = mock(SmallTalkModelPort.class);
        when(smallTalkModel.streamReply("hola")).thenReturn(Flux.just("¡Hola!"));

        MemoryProperties memoryProps = new MemoryProperties(5, 4000, 1);
        QueryRewriteProperties rewriteProps = new QueryRewriteProperties(
                true, true, 3, 4, Duration.ofSeconds(2), 60, false);
        RagProperties ragProps = new RagProperties(
                4, 0.5, 8000, NoContextMode.FIXED_MESSAGE, "Sin contexto", SearchMode.HYBRID);
        SmallTalkProperties smallTalkProps = new SmallTalkProperties(
                true, "pedidos", List.of("hola"), List.of("gracias"), List.of("adios"), List.of("ok"),
                List.of("que haces"));
        SmallTalk smallTalk = smallTalk(true, smallTalkModel);
        ConversationHistory history = new ConversationHistory(
                memoryPort, new HistoryWindow(), new FollowUpQuery(), memoryProps, metrics, smallTalk);
        QueryPreparationService preparation = new QueryPreparationService(
                queryRewriter, new FollowUpQuery(), rewriteProps, memoryProps, metrics);

        StreamChatUseCase localUseCase = new StreamChatUseCase(
                chatModel, knowledgeContext, new ContextSelector(), history, metrics,
                new ChatProperties(4000), ragProps, new NoOpChatTrace(), smallTalk,
                null, null, IntentRoutingProperties.disabled(),
                preparation, rewriteProps);

        StepVerifier.create(localUseCase.stream(new StreamChatCommand(
                "hola", "req-3", "11111111-1111-1111-1111-111111111111")))
                .expectNextMatches(ChatEvent.TokenEvent.class::isInstance)
                .expectNextMatches(ChatEvent.DoneEvent.class::isInstance)
                .verifyComplete();

        verify(queryRewriter, never()).rewrite(any());
        verify(knowledgeContext, never()).retrieveContext(any(), anyInt(), any(), any());
    }
}
