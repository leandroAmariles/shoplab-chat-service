package com.shoplab.chat.architecture.persistence.violations;

import org.springframework.jdbc.core.JdbcTemplate;

/** Fixture: depends on {@code JdbcTemplate}. */
public class UsesJdbcTemplate {

    public Integer one(JdbcTemplate jdbcTemplate) {
        return jdbcTemplate.queryForObject("SELECT 1", Integer.class);
    }
}
