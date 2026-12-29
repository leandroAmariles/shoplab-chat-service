package com.shoplab.chat.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import com.shoplab.chat.support.SqlFixtures;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Every reactive query is a metric through {@code r2dbc-proxy}, without the values of its parameters and without the
 * OpenTelemetry starter of Boot (LAB-137, research D-8).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class QueryObservationTests extends ReactivePersistenceIntegrationTestBase {

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private ConversationMemoryPort memory;

    @Autowired
    private SqlFixtures sql;

    private final ConversationId conversation = new ConversationId(UUID.randomUUID().toString());

    @AfterEach
    void removeTestTurns() {
        sql.update("DELETE FROM chat.conversation_turn WHERE conversation_id = $1",
                UUID.fromString(conversation.value()));
    }

    @Test
    void theQueriesArePublishedAsAMetricWithoutParameterValues() {
        memory.saveTurn(conversation, new ConversationTurn("observed secret question", "observed secret answer"))
                .block(TIMEOUT);
        memory.recent(conversation, 5).block(TIMEOUT);

        String metrics = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build()
                .get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        assertThat(metrics).contains("r2dbc_query_seconds_count")
                .doesNotContain(conversation.value())
                .doesNotContain("observed secret");
    }
}
