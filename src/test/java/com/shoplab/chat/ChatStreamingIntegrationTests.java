package com.shoplab.chat;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.exactly;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.shoplab.chat.support.EmptyKnowledgeContextConfig;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.RegisterExtension;
import reactor.test.StepVerifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The chat endpoint end to end (specs/LAB-12): a real HTTP client against the running backend, with Ollama
 * simulated by WireMock so the suite is deterministic.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "shoplab.chat.rag.no-context-mode=model")
@Import(EmptyKnowledgeContextConfig.class)
class ChatStreamingIntegrationTests extends ReactivePersistenceIntegrationTestBase {

    @RegisterExtension
    static WireMockExtension ollama = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort().gzipDisabled(true)).build();

    @DynamicPropertySource
    static void ollamaUrl(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url", () -> ollama.baseUrl() + "/v1");
    }

    @LocalServerPort
    private int port;

    private ChatTestClient client() {
        return new ChatTestClient(port);
    }

    @Test
    void streamsTheWholeAnswerInOrderAndEndsWithDone() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.fixtureBody()));

        ChatTestClient.Result result = client().post("{\"message\":\"¿Cuánto tarda un envío?\"}");

        assertThat(result.status()).isEqualTo(200);
        assertThat(result.header("Content-Type")).startsWith("text/event-stream");
        assertThat(result.events()).hasSize(GatewayStubs.FIXTURE_FRAGMENTS + 1);
        assertThat(result.last().name()).isEqualTo("done");
        assertThat(result.last().data()).isEqualTo("{\"fragments\":" + GatewayStubs.FIXTURE_FRAGMENTS + "}");
        assertThat(result.text()).isEqualTo(GatewayStubs.FIXTURE_TEXT);
    }

    @Test
    void concurrentRequestsNeverMixTheirFragments() throws Exception {
        int requests = 5;
        for (int i = 0; i < requests; i++) {
            ollama.stubFor(GatewayStubs.chatFor("msg-" + i).willReturn(GatewayStubs
                    .streaming(GatewayStubs.body("R" + i + "-a ", "R" + i + "-b ", "R" + i + "-c"))
                    .withChunkedDribbleDelay(3, 300)));
        }

        List<CompletableFuture<ChatTestClient.Result>> calls = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(requests)) {
            for (int i = 0; i < requests; i++) {
                String message = "{\"message\":\"msg-" + i + "\"}";
                calls.add(CompletableFuture.supplyAsync(() -> client().post(message), executor));
            }
            for (int i = 0; i < requests; i++) {
                ChatTestClient.Result result = calls.get(i).get();
                assertThat(result.status()).isEqualTo(200);
                assertThat(result.text()).isEqualTo("R" + i + "-a R" + i + "-b R" + i + "-c");
                assertThat(result.last().name()).isEqualTo("done");
            }
        }
    }

    @Test
    void theFirstTokenArrivesWhileTheModelIsStillGenerating() {
        ollama.stubFor(GatewayStubs.chatFor("slow").willReturn(GatewayStubs
                .streaming(GatewayStubs.body("uno ", "dos ", "tres ", "cuatro ", "cinco ", "seis ", "siete ",
                        "ocho ", "nueve ", "diez"))
                .withChunkedDribbleDelay(10, 3000)));

        ChatTestClient.Result result = client().post("{\"message\":\"slow\"}");

        long firstTokenMillis = result.events().get(0).at() / 1_000_000;
        long doneMillis = result.last().at() / 1_000_000;
        assertThat(result.events().get(0).name()).isEqualTo("token");
        assertThat(firstTokenMillis).isLessThan(1000);
        assertThat(doneMillis).isGreaterThan(2500);
        assertThat(result.events().stream().filter(e -> "token".equals(e.name())).count())
                .isGreaterThanOrEqualTo(10);
    }

    @Test
    void publishesTheChatMetricsOnThePrometheusEndpoint() throws Exception {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.fixtureBody()));
        client().post("{\"message\":\"¿Cuánto tarda un envío?\"}");

        HttpResponse<String> metrics = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(metrics.body())
                .contains("shoplab_chat_first_token_seconds_bucket")
                .containsPattern("http_server_requests_seconds_count\\{[^}]*application=\"chat-service\"[^}]*"
                        + "uri=\"/api/chat\"[^}]*\\}")
                .containsPattern("shoplab_chat_response_seconds_count\\{[^}]*outcome=\"completed\"[^}]*\\}")
                .containsPattern("shoplab_chat_first_token_seconds_count\\{[^}]*application=\"chat-service\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"message\":\"   \"}", "{\"message\":\"\"}", "{\"message\":null}", "{}"})
    void blankOrMissingMessagesAreRejectedWithoutCallingTheModel(String body) {
        ChatTestClient.Result result = client().post(body, "text/event-stream", "req-bad-1");

        assertThat(result.status()).isEqualTo(400);
        assertThat(result.header("Content-Type")).startsWith("application/json");
        assertThat(result.body()).contains("\"code\":\"SLHD_CHAT_00001\"");
        assertThat(result.header("X-Request-Id")).isEqualTo("req-bad-1");
        ollama.verify(exactly(0), postRequestedFor(urlEqualTo(GatewayStubs.CHAT_PATH)));
    }

    @Test
    void aMessageOverTheLimitIsRejectedAndOneOfExactlyTheLimitIsAccepted() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("ok")));

        ChatTestClient.Result tooLong = client().post("{\"message\":\"" + "x".repeat(4001) + "\"}");
        assertThat(tooLong.status()).isEqualTo(400);
        assertThat(tooLong.body()).contains("\"code\":\"SLHD_CHAT_00001\"");
        ollama.verify(exactly(0), postRequestedFor(urlEqualTo(GatewayStubs.CHAT_PATH)));

        ChatTestClient.Result atLimit = client().post("{\"message\":\"" + "x".repeat(4000) + "\"}");
        assertThat(atLimit.status()).isEqualTo(200);
        assertThat(atLimit.text()).isEqualTo("ok");
    }

    @Test
    void unreadableJsonIsABadRequestWithTheGenericCode() {
        ChatTestClient.Result result = client().post("{\"message\":");

        assertThat(result.status()).isEqualTo(400);
        assertThat(result.body()).contains("\"code\":\"SLHD_GENE_00002\"");
        ollama.verify(exactly(0), postRequestedFor(urlEqualTo(GatewayStubs.CHAT_PATH)));
    }

    @Test
    void aMissingModelBeforeTheAnswerStartsIsServiceUnavailableAsJson() {
        GatewayStubs.stubAnyChat(ollama, aResponse().withStatus(404).withHeader("Content-Type", "application/json")
                .withBody("{\"error\":\"model not found\"}"));

        ChatTestClient.Result result = client().post("{\"message\":\"¿Cuánto tarda un envío?\"}");

        assertThat(result.status()).isEqualTo(503);
        assertThat(result.header("Content-Type")).startsWith("application/json");
        assertThat(result.body()).contains("\"code\":\"SLHD_CHAT_00002\"");
    }

    @Test
    void theRequestIdSentByTheClientIsEchoedOnSuccess() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("ok")));

        ChatTestClient.Result result = client().post("{\"message\":\"¿Cuánto tarda un envío?\"}", "text/event-stream",
                "req-ok-9");

        assertThat(result.header("X-Request-Id")).isEqualTo("req-ok-9");
    }

    @Test
    void closingTheConnectionCancelsTheAnswerAndTheNextRequestIsServedNormally() throws Exception {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("ok")));
        ollama.stubFor(GatewayStubs.chatFor("long").willReturn(GatewayStubs
                .streaming(GatewayStubs.body("a ".repeat(40).split("(?<= )")))
                .withChunkedDribbleDelay(40, 8000)));
        double cancelledBefore = cancelledResponses();
        double errorsBefore = responsesWithOutcome("error");

        StepVerifier.create(client().open("{\"message\":\"long\"}"))
                .assertNext(event -> assertThat(event.event()).isEqualTo("token"))
                .thenCancel()
                .verify(Duration.ofSeconds(10));

        await().atMost(Duration.ofSeconds(3)).untilAsserted(
                () -> assertThat(cancelledResponses()).isEqualTo(cancelledBefore + 1));
        assertThat(responsesWithOutcome("error")).isEqualTo(errorsBefore);
        ChatTestClient.Result next = client().post("{\"message\":\"¿Cuánto tarda un envío?\"}");
        assertThat(next.status()).isEqualTo(200);
        assertThat(next.events().get(0).at() / 1_000_000).isLessThan(2000);
    }

    private double cancelledResponses() throws Exception {
        return responsesWithOutcome("cancelled");
    }

    private double responsesWithOutcome(String outcome) throws Exception {
        String body = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus")).build(),
                HttpResponse.BodyHandlers.ofString()).body();
        return body.lines()
                .filter(line -> line.startsWith("shoplab_chat_response_seconds_count")
                        && line.contains("outcome=\"" + outcome + "\""))
                .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
                .sum();
    }
}
