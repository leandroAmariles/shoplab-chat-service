package com.shoplab.chat.support;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import org.awaitility.Awaitility;

/**
 * Holds locks from a second transaction so a test can make a statement wait, and looks at what is waiting in
 * PostgreSQL. It uses plain JDBC, outside the application and its pools.
 */
public final class DatabaseLocks implements AutoCloseable {

    private final Connection connection;

    private DatabaseLocks(Connection connection) {
        this.connection = connection;
    }

    /** Opens a transaction and runs the locking statement, which stays in force until {@link #release()}. */
    public static DatabaseLocks hold(String lockingSql, Object... args) {
        try {
            Connection connection = TestDatabase.instance().createConnection("");
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(lockingSql)) {
                for (int index = 0; index < args.length; index++) {
                    statement.setObject(index + 1, args[index]);
                }
                statement.execute();
            }
            return new DatabaseLocks(connection);
        } catch (SQLException error) {
            throw new IllegalStateException(error);
        }
    }

    /** Statements that are waiting for a lock and whose text contains the fragment. */
    public static int waiting(String fragment) {
        String sql = "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                + "AND state = 'active' AND wait_event_type = 'Lock' AND position(? in query) > 0";
        try (Connection connection = TestDatabase.instance().createConnection("");
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, fragment);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        } catch (SQLException error) {
            throw new IllegalStateException(error);
        }
    }

    public static void awaitWaiting(String fragment, int statements) {
        Awaitility.await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(20))
                .until(() -> waiting(fragment) == statements);
    }

    /** Ends the transaction, so the statements that wait for it go on. */
    public void release() {
        try (Statement statement = connection.createStatement()) {
            if (!connection.getAutoCommit()) {
                connection.rollback();
                connection.setAutoCommit(true);
            }
            statement.execute("SELECT 1");
        } catch (SQLException error) {
            throw new IllegalStateException(error);
        }
    }

    @Override
    public void close() {
        try {
            if (!connection.isClosed()) {
                release();
                connection.close();
            }
        } catch (SQLException error) {
            throw new IllegalStateException(error);
        }
    }
}
