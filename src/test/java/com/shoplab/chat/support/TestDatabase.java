package com.shoplab.chat.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One throwaway PostgreSQL (same image as the local compose and dev) for the whole test JVM: every application
 * context points at it, so the suite pays the container start once instead of once per context. Testcontainers'
 * reaper removes the container when the JVM exits.
 */
public final class TestDatabase {

    private static final DockerImageName IMAGE = DockerImageName.parse("pgvector/pgvector:0.8.7-pg16")
            .asCompatibleSubstituteFor("postgres");

    /** Each class with its own WireMock port is a new context with its own pool: LAB-114 added several (was 300). */
    private static final int MAX_CONNECTIONS = 600;

    private static PostgreSQLContainer container;

    private TestDatabase() {
    }

    public static synchronized PostgreSQLContainer instance() {
        if (container == null) {
            container = new PostgreSQLContainer(IMAGE);
            // Every cached application context keeps its own connection pool against this one server: the default
            // limit of 100 connections runs out once the suite has enough distinct contexts.
            container.withCommand("postgres", "-c", "max_connections=" + MAX_CONNECTIONS);
            container.start();
        }
        return container;
    }

    /**
     * Points the application (R2DBC) and the schema migrator (JDBC, {@code spring.datasource.*}) to the throwaway
     * database. Tests that need other URLs (an unreachable database) use it and then override one of them.
     */
    public static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.r2dbc.url", () -> r2dbcUrl(instance().getDatabaseName()));
        registry.add("spring.r2dbc.username", () -> instance().getUsername());
        registry.add("spring.r2dbc.password", () -> instance().getPassword());
        registerJdbc(registry);
    }

    /** Points {@code spring.datasource.*} (the migrator and the JDBC adapters) to the throwaway database. */
    public static void registerJdbc(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> instance().getJdbcUrl());
        registry.add("spring.datasource.username", () -> instance().getUsername());
        registry.add("spring.datasource.password", () -> instance().getPassword());
    }

    public static String r2dbcUrl(String database) {
        return "r2dbc:postgresql://%s:%d/%s".formatted(
                instance().getHost(), instance().getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT), database);
    }
}
