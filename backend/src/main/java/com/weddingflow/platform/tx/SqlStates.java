package com.weddingflow.platform.tx;

import java.sql.SQLException;
import java.util.Optional;

/** Finds the SQLSTATE on an exception's cause chain, whatever wraps it (LLD §2.2, §10). */
public final class SqlStates {

    private SqlStates() {
    }

    public static Optional<String> sqlState(Throwable throwable) {
        for (Throwable t = throwable; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return Optional.of(sql.getSQLState());
            }
        }
        return Optional.empty();
    }
}
