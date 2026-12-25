package io.github.guseoh.scree.capture;

import com.mysql.cj.jdbc.JdbcConnection;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.OptionalLong;

final class ConnectorJSessionId {
    private ConnectorJSessionId() {}

    static OptionalLong read(Connection connection) {
        try {
            long id = connection.unwrap(JdbcConnection.class).getId();
            return id > 0 ? OptionalLong.of(id) : OptionalLong.empty();
        } catch (SQLException | RuntimeException | LinkageError unavailable) {
            return OptionalLong.empty();
        }
    }
}
