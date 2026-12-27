package io.github.guseoh.scree.capture;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.OptionalLong;

/**
 * Resolves the physical database backend session ID for MySQL (Connector/J PROCESSLIST_ID)
 * and PostgreSQL (PGConnection.getBackendPID()) without requiring either driver at runtime.
 */
final class DbSessionIdResolver {
    private static final Class<?> PG_CONNECTION_CLASS;
    private static final Method PG_GET_BACKEND_PID;

    static {
        Class<?> pgClass = null;
        Method pidMethod = null;
        try {
            pgClass = Class.forName("org.postgresql.PGConnection");
            pidMethod = pgClass.getMethod("getBackendPID");
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError ignored) {
            // PostgreSQL JDBC driver not present on classpath
        }
        PG_CONNECTION_CLASS = pgClass;
        PG_GET_BACKEND_PID = pidMethod;
    }

    private DbSessionIdResolver() {}

    static OptionalLong read(Connection connection) {
        if (connection == null) {
            return OptionalLong.empty();
        }
        try {
            OptionalLong mysql = ConnectorJSessionId.read(connection);
            if (mysql.isPresent()) {
                return mysql;
            }
            return readPostgresBackendPid(connection);
        } catch (Throwable unavailable) {
            return OptionalLong.empty(); // the lease is still recorded, with an UNAVAILABLE session
        }
    }

    static OptionalLong readPostgresBackendPid(Connection connection) {
        if (PG_CONNECTION_CLASS != null && PG_GET_BACKEND_PID != null) {
            try {
                if (connection.isWrapperFor(PG_CONNECTION_CLASS)) {
                    Object pgConn = connection.unwrap(PG_CONNECTION_CLASS);
                    Object pid = PG_GET_BACKEND_PID.invoke(pgConn);
                    if (pid instanceof Number num && num.longValue() > 0) {
                        return OptionalLong.of(num.longValue());
                    }
                }
            } catch (SQLException | ReflectiveOperationException | RuntimeException ignored) {
                return OptionalLong.empty();
            }
        }
        // Fallback: allow duck-typed test stubs exposing getBackendPID() directly
        try {
            Method m = connection.getClass().getMethod("getBackendPID");
            Object pid = m.invoke(connection);
            if (pid instanceof Number num && num.longValue() > 0) {
                return OptionalLong.of(num.longValue());
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Not a PostgreSQL connection
        }
        return OptionalLong.empty();
    }
}
