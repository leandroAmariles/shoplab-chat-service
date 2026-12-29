package com.shoplab.chat.architecture.persistence.violations;

import javax.sql.DataSource;

/** Fixture: depends on {@code javax.sql}. */
public class UsesJavaxSql {

    public int loginTimeout(DataSource dataSource) throws java.sql.SQLException {
        return dataSource.getLoginTimeout();
    }
}
