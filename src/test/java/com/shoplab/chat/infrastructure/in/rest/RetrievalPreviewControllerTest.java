package com.shoplab.chat.infrastructure.in.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.application.usecase.CandidateReranker;
import com.shoplab.chat.application.usecase.IntentFilterMapper.RoutingPlan;
import com.shoplab.chat.application.usecase.IntentPreviewRouter;
import com.shoplab.chat.application.usecase.IntentPreviewRouter.PreviewRoute;
import com.shoplab.chat.application.usecase.IntentPreviewRouter.Variant;
import com.shoplab.chat.application.usecase.QueryPreparationService;
import com.shoplab.chat.config.QueryRewriteProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.config.RerankProperties;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.TokenUsage;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.ModelIntentClass;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.domain.model.RerankOutcome;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.RewrittenQueryPlan;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.enums.QueryRewriteFallbackReason;
import com.shoplab.chat.domain.model.enums.SearchMode;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@WebFluxTest(RetrievalPreviewController.class)
@TestPropertySource(properties = "shoplab.chat.query-rewrite.preview-enabled=true")
class RetrievalPreviewControllerTest {

    @Autowired
    private WebTestClient webTestClient;

    @MockitoBean
    private QueryPreparationService queryPreparation;

    @MockitoBean
    private KnowledgeContextPort knowledgeContext;

    @MockitoBean
    private CandidateReranker candidateReranker;

    @MockitoBean
    private IntentPreviewRouter intentRouter;

    @TestConfiguration
    static class Config {
        @Bean
        QueryRewriteProperties queryRewriteProperties() {
            return new QueryRewriteProperties(true, true, 3, 4, Duration.ofSeconds(2), 60, true);
        }

        @Bean
        RerankProperties rerankProperties() {
            return new RerankProperties(false, 20, 5, Duration.ofSeconds(2), null);
        }

        @Bean
        RagProperties ragProperties() {
            return new RagProperties(4, 0.6, 8000, NoContextMode.FIXED_MESSAGE, "Sin contexto", SearchMode.HYBRID);
        }
    }

    @Test
    void returnsRewrittenQueriesAndFusedHits() {
        when(queryPreparation.prepare(eq("¿y si es internacional?"), any()))
                .thenReturn(Mono.just(new RewrittenQueryPlan(
                        "¿y si es internacional?",
                        "¿Cuánto tarda el envío internacional?",
                        List.of("¿Cuánto tarda el envío internacional?", "envíos al exterior plazos"),
                        true,
                        true,
                        null)));
        ContextFragment hit = new ContextFragment("envios.md", "Envíos", "Internacional", 1, "10 días.", 0.88);
        when(knowledgeContext.retrieveContext(any(), eq(5), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of(hit))));

        webTestClient.post()
                .uri("/api/v1/chat/retrieval-preview")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {
                          "question": "¿y si es internacional?",
                          "history": [{"question": "¿Cuánto tarda el envío?", "answer": "3 a 5 días."}],
                          "limit": 5,
                          "searchMode": "HYBRID"
                        }
                        """)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.standaloneQuery").isEqualTo("¿Cuánto tarda el envío internacional?")
                .jsonPath("$.rewritten").isEqualTo(true)
                .jsonPath("$.fallbackReason").isEmpty()
                .jsonPath("$.queries.length()").isEqualTo(2)
                .jsonPath("$.hits[0].source").isEqualTo("envios.md");
    }

    @Test
    void namesTheFallbackReasonWhenTheRewriteFellBack() {
        when(queryPreparation.prepare(eq("¿horario?"), any()))
                .thenReturn(Mono.just(RewrittenQueryPlan.single(
                        "¿horario?", "¿horario?", QueryRewriteFallbackReason.TIMEOUT)));
        when(knowledgeContext.retrieveContext(any(), eq(4), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of())));

        webTestClient.post()
                .uri("/api/v1/chat/retrieval-preview")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        {"question": "¿horario?"}
                        """)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.fallbackReason").isEqualTo("TIMEOUT");
    }

    @Test
    void withoutTheRerankFlagTheAnswerIsTheOneOfBeforeLab38() {
        when(queryPreparation.prepare(eq("¿horario?"), any()))
                .thenReturn(Mono.just(RewrittenQueryPlan.single("¿horario?", "¿horario?", null)));
        when(knowledgeContext.retrieveContext(any(), eq(4), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of())));

        webTestClient.post()
                .uri("/api/v1/chat/retrieval-preview")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\": \"¿horario?\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.reranked").isEqualTo(false)
                .jsonPath("$.rerankMillis").isEmpty()
                .jsonPath("$.candidates").isEqualTo(0);
        verify(candidateReranker, never()).rerank(any(), any(), anyInt());
    }

    @Test
    void withTheRerankFlagItRetrievesThePoolAndReturnsTheBestInTheRerankersOrder() {
        when(queryPreparation.prepare(eq("¿plazo?"), any()))
                .thenReturn(Mono.just(RewrittenQueryPlan.single("¿plazo?", "¿plazo?", null)));
        ContextFragment first = new ContextFragment("a.md", "A", "S", 0, "texto a", 0.9);
        ContextFragment second = new ContextFragment("b.md", "B", "S", 1, "texto b", 0.8);
        when(knowledgeContext.retrieveContext(any(), eq(20), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of(first, second))));
        when(candidateReranker.rerank(eq("¿plazo?"), any(), eq(1)))
                .thenReturn(Mono.just(new RerankOutcome(List.of(second), null, 2, Duration.ofMillis(300))));

        webTestClient.post()
                .uri("/api/v1/chat/retrieval-preview")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\": \"¿plazo?\", \"limit\": 1, \"rerank\": true}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.reranked").isEqualTo(true)
                .jsonPath("$.rerankMillis").isEqualTo(300)
                .jsonPath("$.candidates").isEqualTo(2)
                .jsonPath("$.hits.length()").isEqualTo(1)
                .jsonPath("$.hits[0].source").isEqualTo("b.md");
    }

    @Test
    void whenTheRerankerFellBackThePreviewSaysWhy() {
        when(queryPreparation.prepare(eq("¿plazo?"), any()))
                .thenReturn(Mono.just(RewrittenQueryPlan.single("¿plazo?", "¿plazo?", null)));
        ContextFragment first = new ContextFragment("a.md", "A", "S", 0, "texto a", 0.9);
        when(knowledgeContext.retrieveContext(any(), eq(20), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of(first))));
        when(candidateReranker.rerank(eq("¿plazo?"), any(), anyInt())).thenReturn(Mono.just(new RerankOutcome(
                List.of(first), com.shoplab.chat.domain.model.enums.RerankFallbackReason.TIMEOUT, 1,
                Duration.ofSeconds(2))));

        webTestClient.post()
                .uri("/api/v1/chat/retrieval-preview")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\": \"¿plazo?\", \"rerank\": true}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.reranked").isEqualTo(false)
                .jsonPath("$.rerankFallbackReason").isEqualTo("TIMEOUT");
    }

    // --- LAB-121: the preview routed by the intent classifier ---------------------------------------------------

    private void aPlan(String question) {
        when(queryPreparation.prepare(eq(question), any()))
                .thenReturn(Mono.just(RewrittenQueryPlan.single(question, question, null)));
    }

    private static PreviewRoute modelRoute(IntentClassification classification, RetrievalFilterCriteria initial,
            RetrievalFilterCriteria relaxed) {
        return new PreviewRoute(Variant.MODEL, new RoutingPlan(initial, relaxed, 0.6, classification, false),
                classification, 31, null);
    }

    private static final String SOURCE_TEXT = "texto de la fuente que no debe viajar";

    @Test
    void withoutAClassifierTheResponseHasNoIntentBlockAndTheRouterIsNotUsed() {
        aPlan("¿plazo?");
        when(knowledgeContext.retrieveContext(any(), eq(4), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of())));

        webTestClient.post().uri("/api/v1/chat/retrieval-preview").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\": \"¿plazo?\"}")
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.intent").doesNotExist();
        org.mockito.Mockito.verifyNoInteractions(intentRouter);
    }

    @Test
    void theModelVariantRoutesTheSearchAndReportsHowItWasRouted() {
        aPlan("¿plazo?");
        IntentClassification classification = new IntentClassification(QueryIntent.POLICY, 0.81, "ml-service",
                IntentFallbackReason.NONE, IntentFilterHints.empty(), "3", ModelIntentClass.POLITICA, null, null);
        RetrievalFilterCriteria filter = new RetrievalFilterCriteria(RetrievalFilterCriteria.SOURCE_KNOWLEDGE,
                List.of("returns"), null, null, null, null, null);
        when(intentRouter.route(eq(Variant.MODEL), eq("¿plazo?"), any()))
                .thenReturn(Mono.just(modelRoute(classification, filter, RetrievalFilterCriteria.defaultKnowledge())));
        ContextFragment hit = new ContextFragment("devoluciones.md", "D", "S", 0, SOURCE_TEXT, 0.9);
        when(knowledgeContext.retrieveContext(any(), eq(4), eq(filter), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of(hit))));

        webTestClient.post().uri("/api/v1/chat/retrieval-preview").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\": \"¿plazo?\", \"classifier\": \"model\"}")
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.hits[0].source").isEqualTo("devoluciones.md")
                .jsonPath("$.intent.classifier").isEqualTo("ml-service")
                .jsonPath("$.intent.predictedClass").isEqualTo("politica")
                .jsonPath("$.intent.intent").isEqualTo("policy")
                .jsonPath("$.intent.confidence").isEqualTo(0.81)
                .jsonPath("$.intent.modelVersion").isEqualTo("3")
                .jsonPath("$.intent.fallback").isEqualTo("none")
                .jsonPath("$.intent.filtered").isEqualTo(true)
                .jsonPath("$.intent.relaxed").isEqualTo(false)
                .jsonPath("$.intent.classifyMillis").isEqualTo(31);
    }

    @Test
    void anEmptySearchIsRelaxedExactlyOnceAndSaysSo() {
        aPlan("¿plazo?");
        IntentClassification classification = new IntentClassification(QueryIntent.POLICY, 0.81, "ml-service",
                IntentFallbackReason.NONE, IntentFilterHints.empty(), "3", ModelIntentClass.POLITICA, null, null);
        RetrievalFilterCriteria filter = new RetrievalFilterCriteria(RetrievalFilterCriteria.SOURCE_KNOWLEDGE,
                List.of("returns"), null, null, null, null, null);
        RetrievalFilterCriteria relaxed = RetrievalFilterCriteria.defaultKnowledge();
        when(intentRouter.route(eq(Variant.MODEL), any(), any()))
                .thenReturn(Mono.just(modelRoute(classification, filter, relaxed)));
        when(knowledgeContext.retrieveContext(any(), eq(4), eq(filter), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of())));
        ContextFragment hit = new ContextFragment("general.md", "G", "S", 0, SOURCE_TEXT, 0.7);
        when(knowledgeContext.retrieveContext(any(), eq(4), eq(relaxed), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of(hit))));

        webTestClient.post().uri("/api/v1/chat/retrieval-preview").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\": \"¿plazo?\", \"classifier\": \"model\"}")
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.hits[0].source").isEqualTo("general.md")
                .jsonPath("$.intent.relaxed").isEqualTo(true);
        verify(knowledgeContext, org.mockito.Mockito.times(1))
                .retrieveContext(any(), eq(4), eq(relaxed), eq(SearchMode.HYBRID));
    }

    @Test
    void noneAndAFailingVariantReportTheirFallbackWithoutError() {
        aPlan("¿plazo?");
        IntentClassification failed = new IntentClassification(QueryIntent.POLICY, 0.0, "ml-service",
                IntentFallbackReason.ERROR, IntentFilterHints.empty());
        when(intentRouter.route(eq(Variant.MODEL), any(), any())).thenReturn(Mono.just(new PreviewRoute(
                Variant.MODEL, new RoutingPlan(RetrievalFilterCriteria.defaultKnowledge(), null, 0.6, failed, false),
                failed, 12, null)));
        when(knowledgeContext.retrieveContext(any(), eq(4), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of())));

        webTestClient.post().uri("/api/v1/chat/retrieval-preview").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\": \"¿plazo?\", \"classifier\": \"model\"}")
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.intent.fallback").isEqualTo("error")
                .jsonPath("$.intent.filtered").isEqualTo(false)
                .jsonPath("$.intent.intent").isEmpty();
    }

    @Test
    void theLlmVariantReportsItsTokens() {
        aPlan("¿plazo?");
        IntentClassification classification = new IntentClassification(QueryIntent.POLICY, 1.0, "llm-v1",
                IntentFallbackReason.NONE, IntentFilterHints.empty());
        when(intentRouter.route(eq(Variant.LLM), any(), any())).thenReturn(Mono.just(new PreviewRoute(Variant.LLM,
                new RoutingPlan(RetrievalFilterCriteria.defaultKnowledge(), null, 0.6, classification, false),
                classification, 400, new TokenUsage(120, 6))));
        when(knowledgeContext.retrieveContext(any(), eq(4), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of())));

        webTestClient.post().uri("/api/v1/chat/retrieval-preview").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\": \"¿plazo?\", \"classifier\": \"LLM\"}")
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.intent.classifier").isEqualTo("llm-v1")
                .jsonPath("$.intent.tokensIn").isEqualTo(120)
                .jsonPath("$.intent.tokensOut").isEqualTo(6);
    }

    @Test
    void anUnknownClassifierIsABadRequestWithTheTypedError() {
        webTestClient.post().uri("/api/v1/chat/retrieval-preview").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\": \"¿plazo?\", \"classifier\": \"bert\"}")
                .exchange().expectStatus().isBadRequest().expectBody()
                .jsonPath("$.code").isEqualTo("SLHD_CHAT_00016");
        org.mockito.Mockito.verifyNoInteractions(knowledgeContext);
    }

    @Test
    void theResponseNeverCarriesTheTextOfTheQuestionOrTheFragments() {
        aPlan("pregunta-secreta");
        IntentClassification classification = new IntentClassification(QueryIntent.POLICY, 0.9, "ml-service",
                IntentFallbackReason.NONE, IntentFilterHints.empty(), "3", ModelIntentClass.POLITICA, null, null);
        when(intentRouter.route(eq(Variant.MODEL), any(), any())).thenReturn(Mono.just(modelRoute(classification,
                RetrievalFilterCriteria.defaultKnowledge(), null)));
        when(knowledgeContext.retrieveContext(any(), eq(4), any(), eq(SearchMode.HYBRID)))
                .thenReturn(Mono.just(RetrievedContext.vector(List.of(
                        new ContextFragment("a.md", "A", "S", 0, SOURCE_TEXT, 0.9)))));

        String body = webTestClient.post().uri("/api/v1/chat/retrieval-preview")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"question\": \"pregunta-secreta\", \"classifier\": \"model\"}")
                .exchange().expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();

        org.assertj.core.api.Assertions.assertThat(body.substring(body.indexOf("\"intent\"")))
                .doesNotContain("pregunta-secreta").doesNotContain(SOURCE_TEXT);
        org.assertj.core.api.Assertions.assertThat(body).doesNotContain(SOURCE_TEXT);
    }
}
