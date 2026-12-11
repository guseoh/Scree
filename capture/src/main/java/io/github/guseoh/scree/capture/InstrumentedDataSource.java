package io.github.guseoh.scree.capture;

import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalLong;

/** Install directly above the target pool, below any lazy connection proxy. */
public final class InstrumentedDataSource extends DelegatingDataSource {
    private final String poolName;
    private final CaptureSession capture;

    public InstrumentedDataSource(DataSource delegate, String poolName, CaptureSession capture) {
        super(delegate);
        this.poolName = poolName;
        this.capture = capture;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return acquire(obtainTargetDataSource()::getConnection);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        DataSource delegate = obtainTargetDataSource();
        return acquire(() -> delegate.getConnection(username, password));
    }

    private Connection acquire(ConnectionSupplier delegate) throws SQLException {
        long attemptId = capture.id();
        CaptureSession.Observation call = capture.begin();
        if (call == null) {
            return delegate.get();
        }
        Connection raw;
        try {
            raw = delegate.get();
        } catch (SQLException | RuntimeException | Error original) {
            long end = capture.now();
            capture.record(call, end, "LEASE_ACQUIRE", Map.of(
                    "poolName", poolName, "acquireAttemptId", attemptId, "outcome", "FAILURE"), original, 0);
            throw original;
        }
        long end = capture.now();
        long leaseId = capture.id();
        OptionalLong sessionId = ConnectorJSessionId.read(raw);
        Connection wrapped = JdbcLease.wrap(raw, capture, poolName, leaseId, call);
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("poolName", poolName);
        attributes.put("acquireAttemptId", attemptId);
        attributes.put("leaseId", leaseId);
        attributes.put("outcome", "SUCCESS");
        attributes.put("mysqlSessionStatus", sessionId.isPresent() ? "AVAILABLE" : "UNAVAILABLE");
        sessionId.ifPresent(id -> attributes.put("mysqlConnectionId", id));
        capture.record(call, end, "LEASE_ACQUIRE", attributes, null, 1);
        return wrapped;
    }

    @FunctionalInterface
    private interface ConnectionSupplier {
        Connection get() throws SQLException;
    }
}
