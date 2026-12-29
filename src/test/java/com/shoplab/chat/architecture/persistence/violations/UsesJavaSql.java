package com.shoplab.chat.architecture.persistence.violations;

import java.sql.Connection;
import java.sql.SQLException;

/** Fixture: depends on {@code java.sql}. */
public class UsesJavaSql {

    public boolean isOpen(Connection connection) throws SQLException {
        return !connection.isClosed();
    }
}
