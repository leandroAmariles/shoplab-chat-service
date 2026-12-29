package com.shoplab.chat;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.shoplab.chat.support.SqlFixtures;
import com.shoplab.chat.support.EmptyKnowledgeContextConfig;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** With {@code max-turns=0} the memory is off: the identifier is checked, but nothing is read or stored. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "shoplab.chat.rag.no-context-mode=model", "shoplab.chat.memory.max-turns=0"})
@Import(EmptyKnowledgeContextConfig.class)
class ChatMemoryDisabledIntegrationTests extends ReactivePersistenceIntegrationTestBase {

    @RegisterExtension
    static WireMockExtension ollama = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort().gzipDisabled(true)).build();

    @DynamicPropertySource
    static void ollamaUrl(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url", () -> ollama.baseUrl() + "/v1");
    }

    @LocalServerPort
    private int port;

    @Autowired
    private SqlFixtures sql;

    @BeforeEach
    void prepare() {
        ollama.resetAll();
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("Hola ", "mundo")));
    }

    @Test
    void aValidConversationIdIsAcceptedButNothingIsStoredAndTheModelGetsNoHistory() {
        int before = sql.count("SELECT count(*) FROM chat.conversation_turn");

        for (int turn = 0; turn < 2; turn++) {
            ChatTestClient.Result result = new ChatTestClient(port).post(
                    "{\"message\":\"¿Cuánto tarda un envío?\",\"conversationId\":\"" + UUID.randomUUID() + "\"}");
            assertThat(result.status()).isEqualTo(200);
        }

        assertThat(sql.count("SELECT count(*) FROM chat.conversation_turn"))
                .isEqualTo(before);
        ollama.verify(2, postRequestedFor(urlEqualTo(GatewayStubs.CHAT_PATH))
                .withRequestBody(matchingJsonPath("$.messages.length()", equalTo("2"))));
    }

    @Test
    void anInvalidIdentifierIsStillRejected() {
        ChatTestClient.Result result = new ChatTestClient(port).post(
                "{\"message\":\"¿Cuánto tarda un envío?\",\"conversationId\":\"no-es-un-uuid\"}");

        assertThat(result.status()).isEqualTo(400);
        assertThat(result.body()).contains("SLHD_CHAT_00005");
    }
}
