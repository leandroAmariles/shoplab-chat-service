package com.shoplab.chat.support;

import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.r2dbc.autoconfigure.R2dbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base of the tests that start the application: the database is mandatory, so they run against the one PostgreSQL of
 * the test JVM, queried over R2DBC through {@code @ServiceConnection}. Tests that need other URLs (an unreachable
 * database) do not extend it and use {@link TestDatabase#register}.
 *
 * <p>The container is a static field, not a bean, so closing a context never stops it.
 *
 * <p>chat-service migrates in code ({@code spring.flyway.enabled: false}), from {@code spring.datasource.*}, so nobody
 * consumes the {@code FlywayConnectionDetails}: the {@link DynamicPropertySource} below sets those properties, for as
 * long as the schema migrator and the {@code jdbc} mode exist.
 */
@SpringBootTest
@Import(TestDatabaseConfiguration.class)
public abstract class ReactivePersistenceIntegrationTestBase {

    @ServiceConnection(type = {R2dbcConnectionDetails.class, FlywayConnectionDetails.class})
    static final PostgreSQLContainer POSTGRES = TestDatabase.instance();

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        TestDatabase.registerJdbc(registry);
        // No test reaches a real retrieval-service by accident, even if one runs on this machine: the ones that need
        // context use StubKnowledgeContext (LAB-129).
        registry.add("shoplab.retrieval.client.base-url", () -> "http://localhost:1");
    }
}
