package com.shoplab.chat.architecture.persistence.violations.flyway;

import javax.sql.DataSource;

/** Fixture: the configuration of Flyway, in a {@code flyway} package, which the rule allows to use JDBC. */
public class AllowedFlywayConfig {

    public int loginTimeout(DataSource dataSource) throws java.sql.SQLException {
        return dataSource.getLoginTimeout();
    }
}
