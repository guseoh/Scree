package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.JdbcCommitEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.JdbcOtherEvent;
import io.github.guseoh.scree.core.event.JdbcRollbackEvent;
import io.github.guseoh.scree.core.event.LeaseReleaseEvent;
import io.github.guseoh.scree.core.event.NormalizedSql;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.sql.SqlNormalizer;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tracks a single leased JDBC Connection using concrete delegating wrapper classes
 * (zero java.lang.reflect.Proxy, zero Object[] boxing on high-frequency PreparedStatement setters).
 */
final class JdbcLease {
    static final long SLOW_LEASE_CALL_SITE_THRESHOLD_NANOS = 50_000_000L; // 50ms -> 0ns overhead on fast leases

    private final Connection delegate;
    private final CaptureSession capture;
    private final String poolName;
    private final long id;
    private final long leaseStartNanos;
    private final Long acquiredRequestId;
    private final Long acquiredTransactionId;
    private final AtomicBoolean returned = new AtomicBoolean();

    private JdbcLease(Connection delegate, CaptureSession capture, String poolName, long id,
                      CaptureSession.Observation acquired, long leaseStartNanos) {
        this.delegate = delegate;
        this.capture = capture;
        this.poolName = poolName;
        this.id = id;
        this.leaseStartNanos = leaseStartNanos;
        this.acquiredRequestId = acquired.requestId();
        this.acquiredTransactionId = acquired.transactionId();
    }

    static Connection wrap(Connection delegate, CaptureSession capture, String poolName, long id,
                           CaptureSession.Observation acquired) {
        return wrap(delegate, capture, poolName, id, acquired, capture.now());
    }

    static Connection wrap(Connection delegate, CaptureSession capture, String poolName, long id,
                           CaptureSession.Observation acquired, long leaseStartNanos) {
        JdbcLease lease = new JdbcLease(delegate, capture, poolName, id, acquired, leaseStartNanos);
        return new LeasedConnection(delegate, lease);
    }

    Connection rawConnection() {
        return delegate;
    }

    boolean isAccepting() {
        return capture.isAccepting();
    }

    NormalizedSql normalizeSql(String rawSql) {
        if (rawSql == null || !capture.isAccepting()) {
            return null;
        }
        return SqlNormalizer.normalize(rawSql, capture.sqlFingerprintMode()).orElse(null);
    }

    Statement wrapStatement(Statement statement, Connection appConnection) {
        if (!capture.isAccepting()) {
            return statement;
        }
        try {
            return new LeasedStatement(statement, this, appConnection);
        } catch (Throwable failure) {
            closeQuietly(statement, failure);
            throw failure;
        }
    }

    PreparedStatement wrapPrepared(PreparedStatement statement, Connection appConnection, String rawSql) {
        if (!capture.isAccepting()) {
            return statement;
        }
        try {
            return new LeasedPreparedStatement(statement, this, appConnection, normalizeSql(rawSql));
        } catch (Throwable failure) {
            closeQuietly(statement, failure);
            throw failure;
        }
    }

    CallableStatement wrapCallable(CallableStatement statement, Connection appConnection, String rawSql) {
        if (!capture.isAccepting()) {
            return statement;
        }
        try {
            return new LeasedCallableStatement(statement, this, appConnection, normalizeSql(rawSql));
        } catch (Throwable failure) {
            closeQuietly(statement, failure);
            throw failure;
        }
    }

    <T> T observe(String type, String methodName, int paramCount, NormalizedSql sql, SqlCall<T> action)
            throws SQLException {
        boolean release = "LEASE_RELEASE".equals(type);
        CaptureSession.Observation call = capture.begin();
        if (call == null) {
            return action.run();
        }
        T result;
        try {
            result = action.run();
        } catch (Throwable original) {
            long end = capture.now();
            if (release && returned.get()) {
                capture.cancel(call);
            } else {
                recordSafely(call, end, type, methodName, paramCount, sql, original, 0);
            }
            throw original;
        }
        long end = capture.now();
        if (release && !returned.compareAndSet(false, true)) {
            capture.cancel(call);
        } else {
            recordSafely(call, end, type, methodName, paramCount, sql, null, release ? -1 : 0);
        }
        return result;
    }

    void observeVoid(String type, String methodName, int paramCount, NormalizedSql sql, SqlVoidCall action)
            throws SQLException {
        observe(type, methodName, paramCount, sql, () -> {
            action.run();
            return null;
        });
    }

    private void recordSafely(CaptureSession.Observation call, long end, String type, String methodName,
                              int paramCount, NormalizedSql sql, Throwable failure, int leaseDelta) {
        boolean recorded = false;
        try {
            long eventId = capture.nextEventId();
            long start = call.start();
            long duration = end - start;
            String outcome = failure == null ? "SUCCESS" : "FAILURE";
            var error = CaptureSession.safeError(failure);
            ScreeEvent event = switch (type) {
                case "JDBC_EXECUTE" -> new JdbcExecuteEvent(
                        ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                        call.threadId(), call.requestId(), call.transactionId(), poolName, id, methodName,
                        acquiredRequestId, acquiredTransactionId,
                        sql == null ? null : sql.fingerprint(),
                        sql == null ? null : sql.template(),
                        sql == null ? null : sql.kind().name(),
                        outcome, error
                );
                case "JDBC_COMMIT" -> new JdbcCommitEvent(
                        ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                        call.threadId(), call.requestId(), call.transactionId(), poolName, id, methodName,
                        acquiredRequestId, acquiredTransactionId, outcome, error
                );
                case "JDBC_ROLLBACK" -> new JdbcRollbackEvent(
                        ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                        call.threadId(), call.requestId(), call.transactionId(), poolName, id, methodName,
                        paramCount == 0 ? "TRANSACTION" : "SAVEPOINT",
                        acquiredRequestId, acquiredTransactionId, outcome, error
                );
                case "LEASE_RELEASE" -> {
                    String callSite = (end - leaseStartNanos) >= SLOW_LEASE_CALL_SITE_THRESHOLD_NANOS
                            ? CallSiteResolver.resolveApplicationCallSite()
                            : null;
                    yield new LeaseReleaseEvent(
                            ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                            call.threadId(), call.requestId(), call.transactionId(), poolName, id, methodName,
                            acquiredRequestId, acquiredTransactionId, outcome, error, callSite
                    );
                }
                default -> new JdbcOtherEvent(
                        ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                        call.threadId(), call.requestId(), call.transactionId(), poolName, id, methodName,
                        acquiredRequestId, acquiredTransactionId, outcome, error
                );
            };
            capture.record(call, event, leaseDelta);
            recorded = true;
        } catch (RuntimeException suppressed) {
            if (failure != null) {
                failure.addSuppressed(suppressed);
            }
        } finally {
            if (!recorded) {
                capture.cancel(call);
            }
        }
    }

    private static void closeQuietly(Statement statement, Throwable failure) {
        try {
            statement.close();
        } catch (SQLException | RuntimeException suppressed) {
            failure.addSuppressed(suppressed);
        }
    }

    @FunctionalInterface
    interface SqlCall<T> {
        T run() throws SQLException;
    }

    @FunctionalInterface
    interface SqlVoidCall {
        void run() throws SQLException;
    }
}
