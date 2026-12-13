package com.shoplab.chat.infrastructure.out.intent;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import com.shoplab.chat.application.port.out.IntentClassifierException;
import com.shoplab.chat.application.port.out.IntentClassifierException.Kind;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

/**
 * Every way {@code ml-service} can fail becomes a typed error the chat degrades on, with one attempt and without the
 * customer's text or the body of the answer in the message (specs/LAB-121, US3).
 */
class HttpIntentClassifierClientFailureTests {

    private static final String SECRET = "mi tarjeta 4111 1111 1111 1111";
    private static WireMockServer server;
    private HttpIntentClassifierClient client;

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
        client = new HttpIntentClassifierClient(WebClient.builder().baseUrl(server.baseUrl()).build(),
                new IntentHintExtractor(), 0.6);
    }

    private void expectKind(Kind kind) {
        StepVerifier.create(client.classify(new IntentClassificationRequest(SECRET, null, false)))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(IntentClassifierException.class);
                    assertThat(((IntentClassifierException) error).kind()).isEqualTo(kind);
                    assertThat(error.getMessage()).doesNotContain("4111").doesNotContain("tarjeta");
                })
                .verify();
        server.verify(1, postRequestedFor(urlEqualTo("/v1/intent")));
    }

    private void status(int status, String body) {
        server.stubFor(post(urlEqualTo("/v1/intent")).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody(body)));
    }

    @Test
    void aServiceWithoutModelIsNotReady() {
        status(503, "{\"code\":\"SLHD_ML_00005\",\"message\":\"Model unavailable\"}");

        expectKind(Kind.NOT_READY);
    }

    @Test
    void aRejectedRequestIsReportedAsRejected() {
        status(422, "{\"code\":\"SLHD_ML_00001\",\"message\":\"Invalid request\",\"detail\":\"" + SECRET + "\"}");

        expectKind(Kind.REJECTED);
    }

    @Test
    void aBodyTooLargeIsReportedAsRejected() {
        status(413, "{\"code\":\"SLHD_ML_00002\",\"message\":\"Body too large\"}");

        expectKind(Kind.REJECTED);
    }

    @Test
    void anInternalErrorIsAServerError() {
        status(500, "{\"code\":\"SLHD_ML_00007\",\"message\":\"Internal error\"}");

        expectKind(Kind.SERVER_ERROR);
    }

    @Test
    void aMalformedBodyIsAnInvalidResponse() {
        status(200, "esto no es json");

        expectKind(Kind.INVALID_RESPONSE);
    }

    @Test
    void anAnswerThatBreaksTheContractIsAnInvalidResponse() {
        status(200, "{\"modelVersion\":\"3\",\"results\":[{\"intent\":\"politica\",\"probabilities\":"
                + "{\"politica\":0.9,\"producto\":0.9,\"pedido\":0.9,\"escalado\":0.9,\"charla\":0.9}}]}");

        expectKind(Kind.INVALID_RESPONSE);
    }

    @Test
    void anEmptyBodyIsAnInvalidResponse() {
        server.stubFor(post(urlEqualTo("/v1/intent")).willReturn(aResponse().withStatus(200)));

        expectKind(Kind.INVALID_RESPONSE);
    }

    @Test
    void aConnectionThatIsResetIsUnreachable() {
        server.stubFor(post(urlEqualTo("/v1/intent")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        expectKind(Kind.UNREACHABLE);
    }

    @Test
    void aServiceThatIsDownIsUnreachable() {
        WireMockServer gone = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        gone.start();
        String url = gone.baseUrl();
        gone.stop();
        HttpIntentClassifierClient orphan = new HttpIntentClassifierClient(
                WebClient.builder().baseUrl(url).build(), new IntentHintExtractor(), 0.6);

        StepVerifier.create(orphan.classify(new IntentClassificationRequest(SECRET, null, false)))
                .expectErrorSatisfies(error -> assertThat(((IntentClassifierException) error).kind())
                        .isEqualTo(Kind.UNREACHABLE))
                .verify();
    }
}
