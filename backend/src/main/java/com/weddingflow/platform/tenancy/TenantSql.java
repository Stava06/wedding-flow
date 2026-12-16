package com.weddingflow.platform.tenancy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * The one statement that pushes the tenant context into PostgreSQL (TENANCY §6.1): transaction
 * local ({@code is_local = true}), bind parameters, {@code ''} for an absent value.
 */
final class TenantSql {

    static final String APPLY = "SELECT set_config('app.user_id', ?, true), set_config('app.wedding_id', ?, true)";
    static final String BIND_USER = "SELECT set_config('app.user_id', ?, true)";
    static final String BIND_WEDDING = "SELECT set_config('app.wedding_id', ?, true)";

    private TenantSql() {
    }

    static void apply(Connection connection, Optional<UUID> user, Optional<UUID> wedding) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(APPLY)) {
            statement.setString(1, text(user));
            statement.setString(2, text(wedding));
            statement.execute();
        }
    }

    static String text(Optional<UUID> value) {
        return value.map(UUID::toString).orElse("");
    }
}
