package com.shoplab.chat.blockhound;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.infrastructure.out.intent.HttpIntentClassifierClient;
import com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/**
 * The call to {@code ml-service} never blocks a thread of the non-blocking schedulers (specs/LAB-121, FR-023 and the
 * constraint of the plan): the real client runs against a server that answers late, subscribed on {@code parallel()},
 * where BlockHound raises on any blocking call; both the answer and the wait that ends in a timeout arrive normally.
 */
class IntentClassifierNonBlockingTests {

    private static WireMockServer server;

    @BeforeAll
    static void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop();
    }

    private static HttpIntentClassifierClient client() {
        return new HttpIntentClassifierClient(WebClient.builder().baseUrl(server.baseUrl()).build(),
                new IntentHintExtractor(), 0.6);
    }

    private static IntentClassificationRequest request() {
        return new IntentClassificationRequest("busco zapatillas por menos de 200", null, false,
                "¿cuál es el plazo para devolver?");
    }

    @Test
    void aLateAnswerIsReadWithoutBlockingTheNonBlockingScheduler() {
        server.stubFor(post(urlEqualTo("/v1/intent")).willReturn(aResponse().withFixedDelay(150).withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"modelVersion\":\"3\",\"results\":["
                        + "{\"intent\":\"politica\",\"probabilities\":{\"politica\":0.9,\"producto\":0.03,"
                        + "\"pedido\":0.03,\"escalado\":0.02,\"charla\":0.02}},"
                        + "{\"intent\":\"producto\",\"probabilities\":{\"politica\":0.03,\"producto\":0.9,"
                        + "\"pedido\":0.03,\"escalado\":0.02,\"charla\":0.02}}]}")));

        StepVerifier.create(client().classifyAll(List.of(request())).subscribeOn(Schedulers.parallel()))
                .assertNext(results -> {
                    assertThat(results).singleElement().satisfies(result -> {
                        assertThat(result.intent()).isEqualTo(QueryIntent.PRODUCT);
                        assertThat(result.previousIntent()).isEqualTo(QueryIntent.POLICY);
                    });
                })
                .verifyComplete();
    }

    @Test
    void aWaitThatEndsInATimeoutDoesNotBlockEither() {
        server.stubFor(post(urlEqualTo("/v1/intent")).willReturn(aResponse().withFixedDelay(1500).withStatus(200)
                .withBody("{}")));

        StepVerifier.create(client().classifyAll(List.of(request())).timeout(Duration.ofMillis(100))
                        .subscribeOn(Schedulers.parallel()))
                .expectError(TimeoutException.class)
                .verify();
    }
}
