package com.shoplab.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.support.EmptyKnowledgeContextConfig;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Ollama is not running at all: the connection is refused before any answer starts (specs/LAB-12, US3). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "shoplab.chat.rag.no-context-mode=model")
@Import(EmptyKnowledgeContextConfig.class)
class ChatModelDownIntegrationTests extends ReactivePersistenceIntegrationTestBase {

    private static final String UNAVAILABLE_BODY = "\"code\":\"SLHD_CHAT_00002\"";

    @DynamicPropertySource
    static void closedPort(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url", () -> "http://localhost:1/v1");
    }

    @LocalServerPort
    private int port;

    @Test
    void respondsServiceUnavailableAsJsonWhenTheClientAsksForAnEventStream() {
        ChatTestClient.Result result = new ChatTestClient(port)
                .post("{\"message\":\"¿Cuánto tarda un envío?\"}", "text/event-stream", "req-down-1");

        assertThat(result.status()).isEqualTo(503);
        assertThat(result.header("Content-Type")).startsWith("application/json");
        assertThat(result.body()).contains(UNAVAILABLE_BODY);
        assertThat(result.events()).isEmpty();
    }

    @Test
    void respondsServiceUnavailableToAClientThatAcceptsAnything() {
        ChatTestClient.Result result = new ChatTestClient(port)
                .post("{\"message\":\"¿Cuánto tarda un envío?\"}", "*/*", null);

        assertThat(result.status()).isEqualTo(503);
        assertThat(result.body()).contains(UNAVAILABLE_BODY);
    }

    @Test
    void aClientThatOnlyAcceptsJsonIsNotAcceptable() {
        ChatTestClient.Result result = new ChatTestClient(port)
                .post("{\"message\":\"¿Cuánto tarda un envío?\"}", "application/json", null);

        assertThat(result.status()).isEqualTo(406);
    }

    @Test
    void theRequestIdIsReturnedAlsoOnErrors() {
        ChatTestClient.Result result = new ChatTestClient(port)
                .post("{\"message\":\"¿Cuánto tarda un envío?\"}", "text/event-stream", "req-down-2");

        assertThat(result.header("X-Request-Id")).isEqualTo("req-down-2");
    }
}
