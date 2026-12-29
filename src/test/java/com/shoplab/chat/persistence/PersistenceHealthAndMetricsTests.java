package com.shoplab.chat.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * What an operator sees of the reactive database from outside, in the default {@code r2dbc} mode: its health and the
 * use of its pool. The mode {@code jdbc} repeats it in {@link PersistenceHealthAndMetricsJdbcModeTests}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.endpoint.health.show-components=always")
class PersistenceHealthAndMetricsTests extends ReactivePersistenceIntegrationTestBase {

    @Value("${local.server.port}")
    private int port;

    /** In {@code r2dbc} mode there is no JDBC connection to check. */
    boolean hasJdbcHealthIndicator() {
        return false;
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void checksTheReactiveConnectionAndTheReadinessIsUp() {
        WebTestClient.BodyContentSpec health = client().get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.components.r2dbc.status").isEqualTo("UP");
        if (hasJdbcHealthIndicator()) {
            health.jsonPath("$.components.db.status").isEqualTo("UP");
        } else {
            health.jsonPath("$.components.db").doesNotExist();
        }
        client().get().uri("/actuator/health/readiness").exchange().expectStatus().isOk();
    }

    @Test
    void publishesTheUseOfThePool() {
        // The pool opens its first connection when the health above (or any query) asks for one.
        client().get().uri("/actuator/health").exchange().expectStatus().isOk();

        String metrics = client().get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        assertThat(metrics).contains(
                "r2dbc_pool_acquired_connections{application=\"chat-service\"",
                "r2dbc_pool_idle_connections{application=\"chat-service\"",
                "r2dbc_pool_pending_connections{application=\"chat-service\"");
    }
}
