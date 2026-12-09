package com.shoplab.chat.blockhound;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.usecase.CandidateReranker;
import com.shoplab.chat.config.RerankProperties;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RerankOutcome;
import com.shoplab.chat.infrastructure.out.rerank.HttpRerankerClient;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/**
 * The call to the reranker never blocks a thread of the non-blocking schedulers (specs/LAB-38, FR-014): it runs the real
 * client against a server that answers late, subscribed on {@code parallel()}, where BlockHound raises on any blocking
 * call, and both the answer and the timeout fallback must arrive normally.
 */
class RerankNonBlockingTests {

    private static WireMockServer server;

    private static final List<ContextFragment> CANDIDATES = List.of(
            new ContextFragment("a.md", "A", "", 0, "texto de a", 0.9),
            new ContextFragment("b.md", "B", "", 1, "texto de b", 0.8));

    @BeforeAll
    static void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop();
    }

    private static CandidateReranker reranker(Duration timeout) {
        HttpRerankerClient client = new HttpRerankerClient(WebClient.builder().baseUrl(server.baseUrl()).build());
        return new CandidateReranker(client, new RerankProperties(true, 20, 2, timeout, null),
                mock(ChatMetricsPort.class));
    }

    @Test
    void aLateAnswerIsReadWithoutBlockingTheNonBlockingScheduler() {
        server.stubFor(post(urlEqualTo("/rerank")).willReturn(aResponse().withFixedDelay(150).withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"results\":[{\"id\":\"1\",\"score\":2.0,\"rank\":1},"
                        + "{\"id\":\"0\",\"score\":1.0,\"rank\":2}]}")));

        StepVerifier.create(reranker(Duration.ofSeconds(2)).rerank("q", CANDIDATES)
                        .subscribeOn(Schedulers.parallel()))
                .assertNext(outcome -> {
                    assertThat(outcome.reranked()).isTrue();
                    assertThat(outcome.fragments()).extracting(ContextFragment::source).containsExactly("b.md", "a.md");
                })
                .verifyComplete();
    }

    @Test
    void theTimeoutFallbackDoesNotBlockEither() {
        server.stubFor(post(urlEqualTo("/rerank")).willReturn(aResponse().withFixedDelay(1500).withStatus(200)
                .withBody("{\"results\":[]}")));

        StepVerifier.create(reranker(Duration.ofMillis(100)).rerank("q", CANDIDATES)
                        .subscribeOn(Schedulers.parallel()))
                .assertNext((RerankOutcome outcome) -> assertThat(outcome.reranked()).isFalse())
                .verifyComplete();
    }
}
