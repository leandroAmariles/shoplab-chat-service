package com.shoplab.chat.infrastructure.out.knowledge;

import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.shoplab.chat.config.RetrievalClientConfig;
import com.shoplab.chat.config.RetrievalClientProperties;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.enums.SearchMode;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.web.reactive.function.client.WebClient;

/** What the client sends and reads when the hybrid search is requested (specs/LAB-35, contracts/chat-client.md). */
class HttpKnowledgeSearchClientHybridTests {

    private static final String PATH = "/api/knowledge/search";

    @RegisterExtension
    static WireMockExtension retrieval = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort().gzipDisabled(true)).build();

    private final HttpKnowledgeSearchClient client = client();

    private static HttpKnowledgeSearchClient client() {
        var properties = new RetrievalClientProperties(retrieval.baseUrl(), Duration.ofSeconds(5));
        var config = new RetrievalClientConfig();
        return new HttpKnowledgeSearchClient(
                config.retrievalSearchApi(WebClient.builder(), properties), properties.timeout());
    }

    private static String hit(String source, int position, double score, String text, String extra) {
        return ("{\"source\":\"%s\",\"title\":\"T\",\"section\":\"Plazos\",\"position\":%d,\"score\":%s,"
                + "\"text\":\"%s\"%s}").formatted(source, position, score, text, extra);
    }

    private static void answer(String body) {
        retrieval.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody(body)));
    }

    private static final String FUSED = ",\"fusedScore\":0.0327,\"branches\":[\"VECTOR\",\"LEXICAL\"]";

    @Test
    void theHybridModeIsSentAsASearchModeParameterAndTheCountsAreRead() {
        answer("{\"model\":\"bge-m3\",\"mode\":\"HYBRID\",\"degraded\":false,\"vectorCandidates\":20,"
                + "\"lexicalCandidates\":7,\"results\":[" + hit("a.md", 0, 0.91, "primero", FUSED) + "]}");

        RetrievedContext context = client.retrieveContext("plazo 30 días", 4, null, SearchMode.HYBRID).block();

        retrieval.verify(getRequestedFor(urlPathEqualTo(PATH)).withQueryParam("query", equalTo("plazo 30 días"))
                .withQueryParam("limit", equalTo("4")).withQueryParam("searchMode", equalTo("HYBRID")));
        assertThat(context.mode()).isEqualTo(SearchMode.HYBRID);
        assertThat(context.degraded()).isFalse();
        assertThat(context.vectorCandidates()).isEqualTo(20);
        assertThat(context.lexicalCandidates()).isEqualTo(7);
        assertThat(context.fragments()).singleElement().extracting(ContextFragment::score).isEqualTo(0.91);
    }

    @Test
    void aDegradedAnswerIsReportedAsDegraded() {
        answer("{\"model\":\"bge-m3\",\"mode\":\"HYBRID\",\"degraded\":true,\"degradationReason\":\"EMBEDDING_TIMEOUT\","
                + "\"vectorCandidates\":0,\"lexicalCandidates\":2,\"results\":["
                + hit("a.md", 0, 0.0, "primero", ",\"branches\":[\"LEXICAL\"]") + "]}");

        RetrievedContext context = client.retrieveContext("boleto", 4, null, SearchMode.HYBRID).block();

        assertThat(context.degraded()).isTrue();
        assertThat(context.vectorCandidates()).isZero();
        assertThat(context.fragments()).hasSize(1);
    }

    @Test
    void theFiltersTravelTogetherWithTheHybridMode() {
        answer("{\"model\":\"bge-m3\",\"mode\":\"HYBRID\",\"degraded\":false,\"vectorCandidates\":1,"
                + "\"lexicalCandidates\":1,\"results\":[]}");
        RetrievalFilterCriteria filters = new RetrievalFilterCriteria(RetrievalFilterCriteria.SOURCE_KNOWLEDGE,
                List.of("returns"), "policy", null, null, null, null);

        client.retrieveContext("devolución", 4, filters, SearchMode.HYBRID).block();

        retrieval.verify(getRequestedFor(urlPathEqualTo(PATH)).withQueryParam("topics", equalTo("returns"))
                .withQueryParam("documentType", equalTo("policy")).withQueryParam("searchMode", equalTo("HYBRID")));
    }

    @Test
    void theVectorRequestIsTheOneOfBeforeWithoutSearchMode() {
        answer("{\"model\":\"bge-m3\",\"results\":[" + hit("a.md", 0, 0.9, "primero", "") + "]}");

        RetrievedContext viaContext = client.retrieveContext("plazo", 4, null, SearchMode.VECTOR).block();
        List<ContextFragment> viaRetrieve = client.retrieve("plazo", 4).block();

        retrieval.verify(2, getRequestedFor(urlPathEqualTo(PATH)).withQueryParam("searchMode", absent()));
        assertThat(viaContext.mode()).isEqualTo(SearchMode.VECTOR);
        assertThat(viaContext.degraded()).isFalse();
        assertThat(viaContext.fragments()).isEqualTo(viaRetrieve);
    }

    @Test
    void aVectorRequestIgnoresAnyHybridFieldOfTheAnswer() {
        answer("{\"model\":\"bge-m3\",\"degraded\":true,\"vectorCandidates\":9,\"lexicalCandidates\":9,"
                + "\"results\":[" + hit("a.md", 0, 0.9, "primero", "") + "]}");

        RetrievedContext context = client.retrieveContext("plazo", 4, null, SearchMode.VECTOR).block();

        assertThat(context).isEqualTo(RetrievedContext.vector(context.fragments()));
    }

    @Test
    void aHitWithoutTextIsDroppedAlsoInHybridMode() {
        answer("{\"model\":\"bge-m3\",\"mode\":\"HYBRID\",\"degraded\":false,\"vectorCandidates\":2,"
                + "\"lexicalCandidates\":0,\"results\":[" + hit("vacio.md", 0, 0.9, "  ", FUSED) + ","
                + hit("a.md", 1, 0.8, "texto", FUSED) + "]}");

        RetrievedContext context = client.retrieveContext("x", 4, null, SearchMode.HYBRID).block();

        assertThat(context.fragments()).extracting(ContextFragment::source).containsExactly("a.md");
    }

    @Test
    void anAnswerWithoutTheHybridFieldsIsACompleteContextWithZeroCounts() {
        answer("{\"model\":\"bge-m3\",\"results\":[" + hit("a.md", 0, 0.9, "primero", "") + "]}");

        RetrievedContext context = client.retrieveContext("x", 4, null, SearchMode.HYBRID).block();

        assertThat(context.mode()).isEqualTo(SearchMode.HYBRID);
        assertThat(context.degraded()).isFalse();
        assertThat(context.vectorCandidates()).isZero();
        assertThat(context.lexicalCandidates()).isZero();
    }
}
