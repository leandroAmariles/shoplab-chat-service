package com.shoplab.chat.architecture.persistence.violations.transitional;

import javax.sql.DataSource;

/** Fixture: the configuration that declares the {@code DataSource} while both persistence modes coexist. */
public class DatabaseConfig {

    public int loginTimeout(DataSource dataSource) throws java.sql.SQLException {
        return dataSource.getLoginTimeout();
    }
}
