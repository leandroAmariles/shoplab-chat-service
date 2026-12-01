package com.shoplab.chat.infrastructure.out.knowledge;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.shoplab.chat.config.RetrievalClientConfig;
import com.shoplab.chat.config.RetrievalClientProperties;
import com.shoplab.chat.domain.exception.KnowledgeRetrievalException;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.shared.exception.ResponseCodeEnum;
import com.shoplab.chat.shared.infrastructure.in.rest.filter.RequestIdFilter;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

/** The metadata filters of specs/LAB-36 on the wire towards {@code retrieval-service} (contracts/http-api.md). */
class HttpKnowledgeContextAdapterFilterTests {

    private static final String PATH = "/api/knowledge/search";

    @RegisterExtension
    static WireMockExtension retrieval = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort().gzipDisabled(true)).build();

    private final HttpKnowledgeSearchClient client = clientWithTimeout(Duration.ofSeconds(5));

    @BeforeEach
    void resetStubs() {
        retrieval.resetAll();
    }

    private HttpKnowledgeSearchClient clientWithTimeout(Duration timeout) {
        var properties = new RetrievalClientProperties(retrieval.baseUrl(), timeout);
        return new HttpKnowledgeSearchClient(
                new RetrievalClientConfig().retrievalSearchApi(WebClient.builder(), properties), properties.timeout());
    }

    private static void answer(ResponseDefinitionBuilder response) {
        retrieval.stubFor(get(urlPathEqualTo(PATH)).willReturn(response));
    }

    private static ResponseDefinitionBuilder json(int status, String body) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body);
    }

    private static RetrievalFilterCriteria productFilter() {
        return new RetrievalFilterCriteria(RetrievalFilterCriteria.SOURCE_PRODUCT, List.of(), null, "fashion_shoes",
                new BigDecimal("50"), new BigDecimal("200"), true);
    }

    @Test
    void aProductFilterIsSentAsTheOptionalParametersOfTheContract() {
        answer(json(200, "{\"model\":\"bge-m3\",\"results\":[]}"));

        client.retrieve("zapatillas para lluvia", 4, productFilter()).block();

        retrieval.verify(getRequestedFor(urlPathEqualTo(PATH))
                .withQueryParam("query", equalTo("zapatillas para lluvia"))
                .withQueryParam("limit", equalTo("4"))
                .withQueryParam("sourceType", equalTo("PRODUCT"))
                .withQueryParam("category", equalTo("fashion_shoes"))
                .withQueryParam("minPrice", equalTo("50"))
                .withQueryParam("maxPrice", equalTo("200"))
                .withQueryParam("inStock", equalTo("true")));
    }

    @Test
    void aKnowledgeFilterSendsTheTopicsAndTheDocumentType() {
        answer(json(200, "{\"model\":\"bge-m3\",\"results\":[]}"));
        RetrievalFilterCriteria filter = new RetrievalFilterCriteria(RetrievalFilterCriteria.SOURCE_KNOWLEDGE,
                List.of("returns"), "policy", null, null, null, null);

        client.retrieve("devoluciones", 4, filter).block();

        retrieval.verify(getRequestedFor(urlPathEqualTo(PATH))
                .withQueryParam("sourceType", equalTo("KNOWLEDGE"))
                .withQueryParam("topics", equalTo("returns"))
                .withQueryParam("documentType", equalTo("policy")));
    }

    @Test
    void aPlainKnowledgeSearchSendsNoFilterParameterAtAll() {
        answer(json(200, "{\"model\":\"bge-m3\",\"results\":[]}"));

        client.retrieve("devoluciones", 4, RetrievalFilterCriteria.defaultKnowledge()).block();
        client.retrieve("devoluciones", 4).block();

        retrieval.getAllServeEvents().forEach(event -> assertThat(event.getRequest().getUrl())
                .doesNotContain("sourceType").doesNotContain("topics").doesNotContain("category")
                .doesNotContain("Price").doesNotContain("inStock"));
    }

    @Test
    void aProductHitKeepsItsReadableTitleAndSectionAsAContextFragment() {
        answer(json(200, """
                {"model":"bge-m3","results":[{"source":"catalog:olist","title":"Calzado y moda (fashion shoes)",
                "section":"Ref. 1e9e8ef0 · R$ 129,90 · En stock (42)","position":1042,"score":0.78,
                "text":"Categoría: Calzado y moda. Precio de referencia: 129.90 BRL."}]}
                """));

        List<ContextFragment> fragments = client.retrieve("zapatillas", 4, productFilter()).block();

        assertThat(fragments).singleElement().satisfies(fragment -> {
            assertThat(fragment.title()).isEqualTo("Calzado y moda (fashion shoes)");
            assertThat(fragment.section()).isEqualTo("Ref. 1e9e8ef0 · R$ 129,90 · En stock (42)");
            assertThat(fragment.score()).isEqualTo(0.78);
        });
    }

    @Test
    void aFilterThatMatchesNothingIsAnEmptyContextNotAFailure() {
        answer(json(200, "{\"model\":\"bge-m3\",\"results\":[]}"));

        StepVerifier.create(client.retrieve("x", 4, productFilter())).expectNext(List.of()).verifyComplete();
    }

    @Test
    void anInvalidFilterAnswer422IsTheRetrievalErrorOfTheChat() {
        answer(json(422, "{\"code\":\"SLHD_RETR_00014\",\"message\":\"The metadata filter parameters are invalid\"}"));

        StepVerifier.create(client.retrieve("x", 4, productFilter()))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(KnowledgeRetrievalException.class);
                    assertThat(((KnowledgeRetrievalException) error).getResponseCode())
                            .isEqualTo(ResponseCodeEnum.CHAT_CONTEXT_UNAVAILABLE);
                })
                .verify(Duration.ofSeconds(5));
        assertThat(retrieval.getAllServeEvents()).hasSize(1);
    }

    @Test
    void anUnavailableServiceAndASlowOneAreTheRetrievalErrorToo() {
        answer(json(503, "{\"code\":\"SLHD_RETR_00006\",\"message\":\"m\"}"));
        StepVerifier.create(client.retrieve("x", 4, productFilter()))
                .expectError(KnowledgeRetrievalException.class).verify(Duration.ofSeconds(5));

        answer(json(200, "{\"model\":\"bge-m3\",\"results\":[]}").withFixedDelay(2000));
        StepVerifier.create(clientWithTimeout(Duration.ofMillis(200)).retrieve("x", 4, productFilter()))
                .expectError(KnowledgeRetrievalException.class).verify(Duration.ofSeconds(5));
    }

    @Test
    void theCorrelationIdAndTheTraceTravelWithAFilteredSearch() {
        answer(json(200, "{\"model\":\"bge-m3\",\"results\":[]}"));
        Context request = Context.of(RequestIdFilter.MDC_KEY, "req-36", RequestIdFilter.TRACEPARENT_KEY,
                "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01");

        client.retrieve("x", 4, productFilter()).contextWrite(request).block();

        retrieval.verify(getRequestedFor(urlPathEqualTo(PATH))
                .withHeader("X-Request-Id", equalTo("req-36"))
                .withHeader("traceparent", equalTo("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01")));
    }
}
