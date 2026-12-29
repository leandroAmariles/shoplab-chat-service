package com.shoplab.chat.architecture.persistence.violations;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Fixture: depends on {@code JdbcClient}. */
public class UsesJdbcClient {

    public Integer one(JdbcClient jdbcClient) {
        return jdbcClient.sql("SELECT 1").query(Integer.class).single();
    }
}
