package com.shoplab.chat;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.support.StubKnowledgeContext;
import com.shoplab.chat.support.StubKnowledgeContextConfig;
import com.shoplab.chat.support.TestDatabase;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * With a {@code conversationId}, {@code POST /api/chat} sends the same bytes in {@code jdbc} and in {@code r2dbc} mode,
 * except the random value of {@code turnId} (LAB-137, FR-005): sources, tokens, done, a second turn that reads the
 * history and the error of a turn that cannot be saved. Each mode is the real application, started with its
 * connections as command line arguments so that nothing overrides them.
 */
class ChatStreamModeEquivalenceTests {

    private static final String REJECTED = "reject this turn when it is saved";

    @RegisterExtension
    static WireMockExtension ollama = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort().gzipDisabled(true)).build();

    /** Makes the insert of one question fail, to see the error of a turn that cannot be saved. */
    @BeforeAll
    static void rejectOneQuestion() throws SQLException {
        try (ConfigurableApplicationContext migrated = start("r2dbc")) {
            assertThat(migrated.isActive()).isTrue();
        }
        execute("""
                CREATE OR REPLACE FUNCTION chat.reject_test_turn() RETURNS trigger LANGUAGE plpgsql AS $body$
                BEGIN
                    IF NEW.question = '%s' THEN RAISE EXCEPTION 'rejected by the test'; END IF;
                    RETURN NEW;
                END $body$;
                CREATE OR REPLACE TRIGGER reject_test_turn BEFORE INSERT ON chat.conversation_turn
                FOR EACH ROW EXECUTE FUNCTION chat.reject_test_turn()
                """.formatted(REJECTED));
    }

    @AfterAll
    static void removeTheTrigger() throws SQLException {
        execute("DROP TRIGGER IF EXISTS reject_test_turn ON chat.conversation_turn; "
                + "DROP FUNCTION IF EXISTS chat.reject_test_turn()");
    }

    @Test
    void theStreamsOfBothModesAreTheSameByteForByte() throws Exception {
        List<String> jdbc = streams("jdbc");
        List<String> r2dbc = streams("r2dbc");

        assertThat(r2dbc).isEqualTo(jdbc);
        assertThat(r2dbc.get(0)).contains("event:sources", "event:token", "event:done", "\"turnId\":\"ID\"");
        assertThat(r2dbc.get(1)).contains("event:done", "\"turnId\":\"ID\"");
        assertThat(r2dbc.get(2)).contains("event:error", "SLHD_CHAT_00006").doesNotContain("event:done");
    }

    /** A first turn, a second one that reads it and a third one that cannot be saved. */
    private static List<String> streams(String mode) throws Exception {
        String conversation = UUID.randomUUID().toString();
        List<String> streams = new ArrayList<>();
        try (ConfigurableApplicationContext application = start(mode)) {
            application.getBean(StubKnowledgeContext.class).answers(
                    new ContextFragment("shipping.md", "Envios", "Plazos", 0, "Tres dias.", 0.9));
            int port = Integer.parseInt(application.getEnvironment().getProperty("local.server.port"));
            ollama.resetAll();
            GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("Tarda tres dias ", "[1].")));
            for (String question : List.of("¿Cuánto tarda un envío?", "¿Y si es internacional?", REJECTED)) {
                streams.add(ask(port, question, conversation)
                        .replaceAll("\"turnId\":\"[0-9a-f-]{36}\"", "\"turnId\":\"ID\""));
            }
            assertThat(ollama.getAllServeEvents().get(0).getRequest().getBodyAsString())
                    .as("the last request carries the history").contains("Y si es internacional");
        } finally {
            execute("DELETE FROM chat.conversation_turn WHERE conversation_id = '" + conversation + "'");
        }
        return streams;
    }

    private static String ask(int port, String question, String conversation)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/chat"))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .header("X-Request-Id", "equivalence")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"message\":\"" + question + "\",\"conversationId\":\"" + conversation + "\"}"))
                .build();
        HttpResponse<byte[]> response = HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private static ConfigurableApplicationContext start(String mode) {
        PostgreSQLContainer postgres = TestDatabase.instance();
        return new SpringApplicationBuilder(ChatServiceApplication.class, StubKnowledgeContextConfig.class)
                .run("--server.port=0",
                        "--shoplab.persistence.mode=" + mode,
                        "--spring.r2dbc.url=" + TestDatabase.r2dbcUrl(postgres.getDatabaseName()),
                        "--spring.r2dbc.username=" + postgres.getUsername(),
                        "--spring.r2dbc.password=" + postgres.getPassword(),
                        "--spring.datasource.url=" + postgres.getJdbcUrl(),
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword(),
                        "--spring.ai.openai.base-url=" + ollama.baseUrl() + "/v1",
                        "--shoplab.retrieval.client.base-url=http://localhost:1",
                        "--shoplab.chat.rag.no-context-mode=model");
    }

    private static void execute(String sql) throws SQLException {
        try (Connection connection = TestDatabase.instance().createConnection("");
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
