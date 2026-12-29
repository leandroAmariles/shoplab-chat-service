package com.shoplab.chat.persistence;

import org.springframework.boot.test.context.SpringBootTest;

/** The same checks with {@code shoplab.persistence.mode=jdbc}: the JDBC indicator exists next to the reactive one. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"management.endpoint.health.show-components=always", "shoplab.persistence.mode=jdbc"})
class PersistenceHealthAndMetricsJdbcModeTests extends PersistenceHealthAndMetricsTests {

    @Override
    boolean hasJdbcHealthIndicator() {
        return true;
    }
}
