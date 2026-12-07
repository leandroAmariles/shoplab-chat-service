package com.shoplab.chat.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.QueryRewriterPort;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.QueryRewriteProperties;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.QueryRewriteRequest;
import com.shoplab.chat.domain.model.RewrittenQueryResult;
import com.shoplab.chat.domain.model.enums.QueryRewriteFallbackReason;
import com.shoplab.chat.infrastructure.out.gateway.GatewayQueryRewriterAdapter.InvalidRewriteOutputException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class QueryPreparationServiceTest {

    @Mock
    private QueryRewriterPort queryRewriter;

    @Mock
    private ChatMetricsPort metrics;

    private FollowUpQuery followUpQuery;
    private MemoryProperties memoryProperties;

    @BeforeEach
    void setUp() {
        followUpQuery = new FollowUpQuery();
        memoryProperties = new MemoryProperties(5, 4000, 1);
    }

    @Test
    void skipsLlmWhenHistoryIsEmptyAndMultiQueryIsDisabled() {
        QueryRewriteProperties props = new QueryRewriteProperties(
                true, false, 3, 4, Duration.ofSeconds(2), 60, false);
        QueryPreparationService service = new QueryPreparationService(
                queryRewriter, followUpQuery, props, memoryProperties, metrics);

        StepVerifier.create(service.prepare("¿Cuál es el horario?", List.of()))
                .assertNext(plan -> {
                    assertThat(plan.standaloneQuery()).isEqualTo("¿Cuál es el horario?");
                    assertThat(plan.queries()).containsExactly("¿Cuál es el horario?");
                    assertThat(plan.rewritten()).isFalse();
                    assertThat(plan.multiQueryUsed()).isFalse();
                    assertThat(plan.fallbackReason()).isNull();
                })
                .verifyComplete();

        verify(queryRewriter, never()).rewrite(any());
    }

    @Test
    void rewritesFollowUpWithHistoryAndCapsHistoryWindow() {
        QueryRewriteProperties props = new QueryRewriteProperties(
                true, false, 3, 2, Duration.ofSeconds(2), 60, false);
        QueryPreparationService service = new QueryPreparationService(
                queryRewriter, followUpQuery, props, memoryProperties, metrics);

        List<ConversationTurn> history = List.of(
                new ConversationTurn("T1", "A1"),
                new ConversationTurn("T2", "A2"),
                new ConversationTurn("¿Cuánto tarda el envío?", "De 3 a 5 días."));
        when(queryRewriter.rewrite(any()))
                .thenReturn(Mono.just(new RewrittenQueryResult("¿Cuánto tarda el envío internacional?", List.of())));

        StepVerifier.create(service.prepare("¿y si es internacional?", history))
                .assertNext(plan -> {
                    assertThat(plan.originalMessage()).isEqualTo("¿y si es internacional?");
                    assertThat(plan.standaloneQuery()).isEqualTo("¿Cuánto tarda el envío internacional?");
                    assertThat(plan.queries()).containsExactly("¿Cuánto tarda el envío internacional?");
                    assertThat(plan.rewritten()).isTrue();
                    assertThat(plan.multiQueryUsed()).isFalse();
                })
                .verifyComplete();

        ArgumentCaptor<QueryRewriteRequest> captor = ArgumentCaptor.forClass(QueryRewriteRequest.class);
        verify(queryRewriter).rewrite(captor.capture());
        assertThat(captor.getValue().recentTurns()).hasSize(2);
        assertThat(captor.getValue().recentTurns().get(0).question()).isEqualTo("T2");
        verify(metrics).recordQueryRewrite(any(), eq(true), eq(false), eq(1), isNull());
    }

    @Test
    void normalizesDeduplicatesAndCapsMultiQueryVariants() {
        QueryRewriteProperties props = new QueryRewriteProperties(
                true, true, 3, 4, Duration.ofSeconds(2), 60, false);
        QueryPreparationService service = new QueryPreparationService(
                queryRewriter, followUpQuery, props, memoryProperties, metrics);

        when(queryRewriter.rewrite(any())).thenReturn(Mono.just(new RewrittenQueryResult(
                "plazo de devolución",
                List.of("1. Plazo de devolución", "  ", "- tiempo para devolver producto",
                        "* condiciones devolución compra", "variante extra ignorada"))));

        StepVerifier.create(service.prepare("¿plazo?", List.of(new ConversationTurn("Hola", "Hola"))))
                .assertNext(plan -> {
                    assertThat(plan.queries()).containsExactly(
                            "plazo de devolución",
                            "tiempo para devolver producto",
                            "condiciones devolución compra");
                    assertThat(plan.multiQueryUsed()).isTrue();
                })
                .verifyComplete();
    }

    @Test
    void fallsBackToDeterministicFollowUpOnTimeoutOrError() {
        QueryRewriteProperties props = new QueryRewriteProperties(
                true, true, 3, 4, Duration.ofMillis(100), 60, false);
        QueryPreparationService service = new QueryPreparationService(
                queryRewriter, followUpQuery, props, memoryProperties, metrics);

        List<ConversationTurn> history = List.of(new ConversationTurn("¿Envío?", "3 días."));
        when(queryRewriter.rewrite(any())).thenReturn(Mono.error(new TimeoutException("slow")));

        StepVerifier.create(service.prepare("¿y si es internacional?", history))
                .assertNext(plan -> {
                    assertThat(plan.standaloneQuery()).isEqualTo("¿Envío?\n¿y si es internacional?");
                    assertThat(plan.queries()).containsExactly("¿Envío?\n¿y si es internacional?");
                    assertThat(plan.rewritten()).isFalse();
                    assertThat(plan.fallbackReason()).isEqualTo(QueryRewriteFallbackReason.TIMEOUT);
                })
                .verifyComplete();

        verify(metrics).recordQueryRewrite(any(), eq(false), eq(false), eq(1), eq(QueryRewriteFallbackReason.TIMEOUT));
    }

    @Test
    void fallsBackWithInvalidOutputWhenStandaloneQueryIsBlankWithHistory() {
        QueryRewriteProperties props = new QueryRewriteProperties(
                true, true, 3, 4, Duration.ofSeconds(2), 60, false);
        QueryPreparationService service = new QueryPreparationService(
                queryRewriter, followUpQuery, props, memoryProperties, metrics);

        List<ConversationTurn> history = List.of(new ConversationTurn("¿Envío?", "3 días."));
        when(queryRewriter.rewrite(any())).thenReturn(Mono.just(new RewrittenQueryResult("   ", List.of("v1"))));

        StepVerifier.create(service.prepare("¿y si es internacional?", history))
                .assertNext(plan -> {
                    assertThat(plan.fallbackReason()).isEqualTo(QueryRewriteFallbackReason.INVALID_OUTPUT);
                    assertThat(plan.queries()).containsExactly("¿Envío?\n¿y si es internacional?");
                })
                .verifyComplete();

        verify(metrics).recordQueryRewrite(
                any(), anyBoolean(), anyBoolean(), anyInt(), eq(QueryRewriteFallbackReason.INVALID_OUTPUT));
    }

    @Test
    void fallsBackWithModelErrorOnGenericException() {
        QueryRewriteProperties props = new QueryRewriteProperties(
                true, true, 3, 4, Duration.ofSeconds(2), 60, false);
        QueryPreparationService service = new QueryPreparationService(
                queryRewriter, followUpQuery, props, memoryProperties, metrics);

        when(queryRewriter.rewrite(any())).thenReturn(Mono.error(new InvalidRewriteOutputException("bad json")));

        StepVerifier.create(service.prepare("¿horario?", List.of()))
                .assertNext(plan -> assertThat(plan.fallbackReason())
                        .isEqualTo(QueryRewriteFallbackReason.INVALID_OUTPUT))
                .verifyComplete();
    }
}
