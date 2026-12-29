package com.shoplab.chat.persistence;

import org.springframework.boot.test.context.SpringBootTest;

/** In {@code jdbc} mode the readiness still follows the reactive URL, and says nothing of the JDBC pool. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "shoplab.persistence.mode=jdbc")
class DatabaseUnavailableReadinessJdbcModeTests extends DatabaseUnavailableReadinessTests {
}
