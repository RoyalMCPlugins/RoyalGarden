package com.mystipixel.royalgarden.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** One database connection for one thread's work, opened when it is needed and again after it broke. */
final class Link implements AutoCloseable {

    interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private static final int DEADLOCK = 1213;
    private static final int LOCK_TIMEOUT = 1205;
    private static final int DUPLICATE = 1062;
    private static final int ATTEMPTS = 4;

    private final SqlSettings settings;
    private volatile Connection open;

    Link(SqlSettings settings) {
        this.settings = settings;
    }

    /** Runs all of {@code work} or none of it, again if another server's transaction was in the way. */
    synchronized <T> T transaction(Work<T> work) throws SQLException {
        for (int attempt = 1; ; attempt++) {
            Connection connection = connection();
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException failed) {
                undo(connection);
                if (!(failed instanceof SQLException sql) || attempt == ATTEMPTS
                        || (sql.getErrorCode() != DEADLOCK && sql.getErrorCode() != LOCK_TIMEOUT)) {
                    throw failed;
                }
            }
        }
    }

    private Connection connection() throws SQLException {
        if (open != null) {
            try {
                if (!open.isClosed() && open.isValid(5)) {
                    return open;
                }
            } catch (SQLException broken) {
                // opened again below
            }
            close();
        }
        Connection fresh = settings.connect();
        try {
            // each statement sees what was committed before it, not before the transaction began
            fresh.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            fresh.setAutoCommit(false);
            try (Statement statement = fresh.createStatement()) {
                // UNIX_TIMESTAMP(NOW(3)) would jump by an hour where clocks are changed twice a year
                statement.execute("SET SESSION time_zone = '+00:00'");
                statement.execute("SET SESSION innodb_lock_wait_timeout = 10");
            }
        } catch (SQLException failed) {
            fresh.close();
            throw failed;
        }
        open = fresh;
        return fresh;
    }

    private void undo(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException broken) {
            close();
        }
    }

    /** Ends what is running now, from another thread. */
    void abort() {
        Connection now = open;
        if (now != null) {
            try {
                now.abort(Runnable::run);
            } catch (SQLException ignored) {
                // it is gone either way
            }
        }
    }

    static boolean isDuplicate(SQLException error) {
        return error.getErrorCode() == DUPLICATE;
    }

    @Override
    public synchronized void close() {
        Connection was = open;
        open = null;
        if (was != null) {
            try {
                was.close();
            } catch (SQLException ignored) {
                // it is gone either way
            }
        }
    }
}
