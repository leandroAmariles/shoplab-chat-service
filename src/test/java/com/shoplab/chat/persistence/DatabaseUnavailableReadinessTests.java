package com.shoplab.chat.persistence;

import com.shoplab.chat.support.TestDatabase;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * With the reactive database out of reach the service stays alive but stops being ready for traffic. It does not extend
 * the common base: the migration needs the real database ({@code spring.datasource.*}), so only the reactive URL breaks.
 * The readiness depends on {@code R2DBC_URL} in the {@code jdbc} mode too, and the subclass proves it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DatabaseUnavailableReadinessTests {

    @Value("${local.server.port}")
    private int port;

    @DynamicPropertySource
    static void unreachableReactiveDatabase(DynamicPropertyRegistry registry) {
        TestDatabase.register(registry);
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://localhost:1/chat");
    }

    @Test
    void isNotReadyButStaysAlive() {
        WebTestClient client = WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(20))
                .build();

        client.get().uri("/actuator/health/readiness").exchange().expectStatus().isEqualTo(503);
        client.get().uri("/actuator/health/liveness").exchange().expectStatus().isOk();
    }
}
