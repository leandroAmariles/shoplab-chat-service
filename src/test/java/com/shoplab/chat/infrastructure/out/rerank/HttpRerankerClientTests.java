package com.shoplab.chat.infrastructure.out.rerank;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.usecase.CandidateReranker;
import com.shoplab.chat.config.RerankProperties;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RerankedCandidate;
import com.shoplab.chat.domain.model.enums.RerankFallbackReason;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

/** The call to rerank-service: the body it sends, the answer it reads, and what every failure looks like. */
class HttpRerankerClientTests {

    private static WireMockServer server;
    private HttpRerankerClient client;

    private static final List<ContextFragment> CANDIDATES = List.of(
            new ContextFragment("a.md", "A", "", 0, "texto de a", 0.9),
            new ContextFragment("b.md", "B", "", 1, "texto de b", 0.8),
            new ContextFragment("c.md", "C", "", 2, "texto de c", 0.7));

    @BeforeAll
    static void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop();
    }

    @BeforeEach
    void setUp() {
        server.resetAll();
        client = new HttpRerankerClient(WebClient.builder().baseUrl(server.baseUrl()).build());
    }

    private void answer(int status, String body) {
        server.stubFor(post(urlEqualTo("/rerank")).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody(body)));
    }

    @Test
    void sendsTheQuestionTheNumberedCandidatesAndTheNumberToKeep() {
        answer(200, "{\"model\":\"m\",\"results\":[{\"id\":\"2\",\"score\":3.5,\"rank\":1}]}");

        StepVerifier.create(client.rerank("¿plazo?", CANDIDATES, 1)).expectNextCount(1).verifyComplete();

        server.verify(postRequestedFor(urlEqualTo("/rerank")).withRequestBody(equalToJson("""
                {"query":"¿plazo?","topN":1,"candidates":[{"id":"0","text":"texto de a"},
                {"id":"1","text":"texto de b"},{"id":"2","text":"texto de c"}]}""")));
    }

    @Test
    void readsTheRankingAsPositionsOfTheCandidatesSent() {
        answer(200, "{\"model\":\"m\",\"results\":[{\"id\":\"2\",\"score\":3.5,\"rank\":1},"
                + "{\"id\":\"0\",\"score\":-1.25,\"rank\":2}]}");

        StepVerifier.create(client.rerank("q", CANDIDATES, 2))
                .assertNext(ranking -> assertThat(ranking).containsExactly(
                        new RerankedCandidate(2, 3.5), new RerankedCandidate(0, -1.25)))
                .verifyComplete();
    }

    @Test
    void anErrorStatusIsTheErrorOfTheMono() {
        answer(503, "{\"code\":\"SLHD_RERANK_00003\",\"message\":\"loading\"}");

        StepVerifier.create(client.rerank("q", CANDIDATES, 2)).expectError().verify();
    }

    @Test
    void aBodyWithoutResultsIsAnIllegalAnswer() {
        answer(200, "{\"model\":\"m\"}");

        StepVerifier.create(client.rerank("q", CANDIDATES, 2)).expectError(IllegalArgumentException.class).verify();
    }

    @Test
    void anIdThatIsNotOneWeSentIsAnIllegalAnswer() {
        answer(200, "{\"model\":\"m\",\"results\":[{\"id\":\"x\",\"score\":1.0,\"rank\":1}]}");

        StepVerifier.create(client.rerank("q", CANDIDATES, 2)).expectError(NumberFormatException.class).verify();
    }

    @Test
    void anEmptyBodyIsAnError() {
        answer(200, "");

        StepVerifier.create(client.rerank("q", CANDIDATES, 2)).expectError().verify();
    }

    @Test
    void thePolicyTurnsEveryFailureOfTheClientIntoTheOrderOfTheSearch() {
        CandidateReranker reranker = new CandidateReranker(client,
                new RerankProperties(true, 20, 2, Duration.ofMillis(300), null), mock(ChatMetricsPort.class));

        answer(503, "{}");
        assertThat(reranker.rerank("q", CANDIDATES).block().fallbackReason())
                .isEqualTo(RerankFallbackReason.UNAVAILABLE);

        answer(200, "{\"results\":[{\"id\":\"9\",\"score\":1.0,\"rank\":1}]}");
        assertThat(reranker.rerank("q", CANDIDATES).block().fallbackReason())
                .isEqualTo(RerankFallbackReason.INVALID_RESPONSE);

        answer(200, "{\"results\":[{\"id\":\"zzz\",\"score\":1.0,\"rank\":1}]}");
        assertThat(reranker.rerank("q", CANDIDATES).block().fallbackReason())
                .isEqualTo(RerankFallbackReason.INVALID_RESPONSE);

        server.stubFor(post(urlEqualTo("/rerank")).willReturn(aResponse().withFixedDelay(1500).withStatus(200)
                .withBody("{\"results\":[{\"id\":\"1\",\"score\":1.0,\"rank\":1}]}")));
        assertThat(reranker.rerank("q", CANDIDATES).block().fallbackReason())
                .isEqualTo(RerankFallbackReason.TIMEOUT);
    }

    @Test
    void aServiceThatIsDownIsUnavailable() {
        int port = server.port();
        WireMockServer other = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        other.start();
        int closed = other.port();
        other.stop();
        HttpRerankerClient dead = new HttpRerankerClient(WebClient.builder().baseUrl("http://127.0.0.1:" + closed)
                .build());
        CandidateReranker reranker = new CandidateReranker(dead,
                new RerankProperties(true, 20, 2, Duration.ofMillis(500), null), mock(ChatMetricsPort.class));

        assertThat(reranker.rerank("q", CANDIDATES).block().fallbackReason())
                .isEqualTo(RerankFallbackReason.UNAVAILABLE);
        assertThat(port).isNotEqualTo(closed);
    }
}
