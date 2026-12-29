package com.shoplab.chat.architecture.persistence.violations.transitional;

import org.springframework.jdbc.core.JdbcTemplate;

/** Fixture: a JDBC adapter that a service in migration keeps in a package of its own while both modes coexist. */
public class LegacyJdbcAdapter {

    public Integer one(JdbcTemplate jdbcTemplate) {
        return jdbcTemplate.queryForObject("SELECT 1", Integer.class);
    }
}
