package com.weddingflow.platform.tx;

import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.Optional;

/** Finds the SQLSTATE on an exception's cause chain, whatever wraps it (LLD §2.2, §10). */
public final class SqlStates {

    private SqlStates() {
    }

    public static Optional<String> sqlState(Throwable throwable) {
        return sqlException(throwable).map(SQLException::getSQLState);
    }

    /**
     * The name of the violated constraint, as the server reported it (pgjdbc's
     * {@code ServerErrorMessage.getConstraint()}). Read reflectively, because the driver is a
     * runtime-only dependency; empty for other drivers or when the server sent none.
     */
    public static Optional<String> constraintName(Throwable throwable) {
        return sqlException(throwable).flatMap(sql -> {
            try {
                Method serverError = sql.getClass().getMethod("getServerErrorMessage");
                Object message = serverError.invoke(sql);
                if (message == null) {
                    return Optional.empty();
                }
                Object constraint = message.getClass().getMethod("getConstraint").invoke(message);
                return Optional.ofNullable((String) constraint);
            } catch (ReflectiveOperationException | ClassCastException e) {
                return Optional.empty();
            }
        });
    }

    private static Optional<SQLException> sqlException(Throwable throwable) {
        for (Throwable t = throwable; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return Optional.of(sql);
            }
        }
        return Optional.empty();
    }
}
