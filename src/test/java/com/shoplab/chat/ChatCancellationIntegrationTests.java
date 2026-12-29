package com.shoplab.chat;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static com.shoplab.chat.support.RecordedSpansConfig.SPANS;
import static com.shoplab.chat.support.RecordedSpansConfig.attr;
import static com.shoplab.chat.support.RecordedSpansConfig.flush;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.shoplab.chat.application.port.out.ChatTracePort;
import com.shoplab.chat.infrastructure.out.tracing.DerivedTraceIdGenerator;
import com.shoplab.chat.support.DatabaseLocks;
import com.shoplab.chat.support.EmptyKnowledgeContextConfig;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import com.shoplab.chat.support.RecordedSpansConfig;
import com.shoplab.chat.support.SqlFixtures;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * A client that closes the connection stops the server's work: the read of the history disappears from PostgreSQL, no
 * turn is stored, and the answer counts once as cancelled, not as a failure of the memory (LAB-137, US2). The client
 * is a plain socket so that the connection is really cut.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "shoplab.chat.rag.no-context-mode=model")
@Import({EmptyKnowledgeContextConfig.class, RecordedSpansConfig.class})
class ChatCancellationIntegrationTests extends ReactivePersistenceIntegrationTestBase {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String READ = "SELECT question, answer FROM chat.conversation_turn";

    @RegisterExtension
    static WireMockExtension ollama = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort().gzipDisabled(true)).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("shoplab.persistence.mode", () -> "r2dbc");
        registry.add("spring.ai.openai.base-url", () -> ollama.baseUrl() + "/v1");
        RecordedSpansConfig.enableTracing(registry);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private ChatTracePort chatTrace;

    @Autowired
    private MeterRegistry meters;

    @Autowired
    private SqlFixtures sql;

    private final String conversation = UUID.randomUUID().toString();

    @BeforeEach
    void prepare() {
        SPANS.reset();
        ollama.resetAll();
    }

    @AfterEach
    void removeTestTurns() {
        sql.update("DELETE FROM chat.conversation_turn WHERE conversation_id = $1::uuid", conversation);
    }

    @Test
    void cuttingTheConnectionBeforeTheFirstEventStopsTheReadInTheServer() throws Exception {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("uno")));
        double cancelledBefore = responses("cancelled");
        double failuresBefore = memoryFailures();

        try (DatabaseLocks lock = DatabaseLocks.hold(
                "LOCK TABLE chat.conversation_turn IN ACCESS EXCLUSIVE MODE")) {
            try (Socket client = send("cancel-before-first-event")) {
                DatabaseLocks.awaitWaiting(READ, 1);
            }

            await().atMost(Duration.ofSeconds(2)).until(() -> DatabaseLocks.waiting(READ) == 0);
            lock.release();
        }

        awaitCancelled("cancel-before-first-event", cancelledBefore);
        assertThat(memoryFailures()).isEqualTo(failuresBefore);
        assertThat(ollama.getAllServeEvents()).isEmpty();
        assertThat(storedTurns()).isZero();
    }

    @Test
    void cuttingTheConnectionInTheMiddleOfTheAnswerStoresNoTurn() throws Exception {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("uno ", "dos ", "tres ",
                "cuatro ", "cinco ", "seis ", "siete ", "ocho ")).withChunkedDribbleDelay(8, 4_000));
        double cancelledBefore = responses("cancelled");
        double failuresBefore = memoryFailures();

        try (Socket client = send("cancel-mid-answer")) {
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            String line = reader.readLine();
            while (line != null && !line.startsWith("event:token")) {
                line = reader.readLine();
            }
            assertThat(line).isNotNull();
        }

        awaitCancelled("cancel-mid-answer", cancelledBefore);
        assertThat(memoryFailures()).isEqualTo(failuresBefore);
        assertThat(storedTurns()).isZero();
    }

    private Socket send(String requestId) throws IOException {
        String body = "{\"message\":\"Cual es el plazo de devolucion?\",\"conversationId\":\"" + conversation + "\"}";
        byte[] content = body.getBytes(StandardCharsets.UTF_8);
        String head = "POST /api/chat HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n"
                + "Accept: text/event-stream\r\nX-Request-Id: " + requestId + "\r\nContent-Length: " + content.length
                + "\r\n\r\n";
        Socket socket = new Socket("localhost", port);
        socket.setSoTimeout((int) TIMEOUT.toMillis());
        socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().write(content);
        socket.getOutputStream().flush();
        return socket;
    }

    /** The answer counts once as cancelled, in the metrics and in the trace. */
    private void awaitCancelled(String requestId, double cancelledBefore) {
        String traceId = DerivedTraceIdGenerator.traceIdOf(requestId);
        await().atMost(TIMEOUT).untilAsserted(() -> {
            flush(chatTrace);
            List<SpanData> roots = SPANS.getFinishedSpanItems().stream()
                    .filter(span -> span.getTraceId().equals(traceId) && span.getName().equals("chat-turn"))
                    .toList();
            assertThat(roots).hasSize(1);
            assertThat(attr(roots.get(0), "langfuse.trace.metadata.result")).isEqualTo("cancelled");
        });
        assertThat(responses("cancelled")).isEqualTo(cancelledBefore + 1);
    }

    private double responses(String outcome) {
        return meters.find("shoplab.chat.response").tag("outcome", outcome).timers().stream()
                .mapToDouble(timer -> timer.count()).sum();
    }

    private double memoryFailures() {
        return meters.find("shoplab.chat.memory.failures").counters().stream()
                .mapToDouble(counter -> counter.count()).sum();
    }

    private int storedTurns() {
        return sql.count("SELECT count(*) FROM chat.conversation_turn WHERE conversation_id = $1::uuid",
                conversation);
    }
}
