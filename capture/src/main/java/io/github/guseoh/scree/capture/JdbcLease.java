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
    private final boolean traceSite;
    private final Long acquiredRequestId;
    private final Long acquiredTransactionId;
    private final AtomicBoolean returned = new AtomicBoolean();

    private JdbcLease(Connection delegate, CaptureSession capture, String poolName, long id,
                      CaptureSession.Observation acquired, long leaseStartNanos, boolean traceSite) {
        this.delegate = delegate;
        this.capture = capture;
        this.poolName = poolName;
        this.id = id;
        this.leaseStartNanos = leaseStartNanos;
        this.traceSite = traceSite;
        this.acquiredRequestId = acquired.requestId();
        this.acquiredTransactionId = acquired.transactionId();
    }

    static Connection wrap(Connection delegate, CaptureSession capture, String poolName, long id,
                           CaptureSession.Observation acquired) {
        return wrap(delegate, capture, poolName, id, acquired, capture.now(), capture.sampleCallSite());
    }

    static Connection wrap(Connection delegate, CaptureSession capture, String poolName, long id,
                           CaptureSession.Observation acquired, long leaseStartNanos, boolean traceSite) {
        JdbcLease lease = new JdbcLease(delegate, capture, poolName, id, acquired, leaseStartNanos, traceSite);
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
        try {
            return SqlNormalizer.normalize(rawSql, capture.sqlFingerprintMode()).orElse(null);
        } catch (Throwable failure) {
            // Observation must never fail the application's SQL: the execution is still recorded, without SQL identity.
            capture.sqlAnalysisFailed();
            return null;
        }
    }

    Statement wrapStatement(Statement statement, Connection appConnection) {
        if (!capture.isAccepting()) {
            return statement;
        }
        try {
            return new LeasedStatement(statement, this, appConnection);
        } catch (Throwable failure) {
            capture.observationFailed();
            return statement;
        }
    }

    PreparedStatement wrapPrepared(PreparedStatement statement, Connection appConnection, String rawSql) {
        if (!capture.isAccepting()) {
            return statement;
        }
        try {
            return new LeasedPreparedStatement(statement, this, appConnection, normalizeSql(rawSql));
        } catch (Throwable failure) {
            capture.observationFailed();
            return statement;
        }
    }

    CallableStatement wrapCallable(CallableStatement statement, Connection appConnection, String rawSql) {
        if (!capture.isAccepting()) {
            return statement;
        }
        try {
            return new LeasedCallableStatement(statement, this, appConnection, normalizeSql(rawSql));
        } catch (Throwable failure) {
            capture.observationFailed();
            return statement;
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
            finish(call, type, methodName, paramCount, sql, original, release);
            throw original;
        }
        if ("ResultSet.next".equals(methodName)) {
            methodName = Boolean.TRUE.equals(result) ? "ResultSet.next.row" : "ResultSet.next.end";
        }
        finish(call, type, methodName, paramCount, sql, null, release);
        return result;
    }

    void observeVoid(String type, String methodName, int paramCount, NormalizedSql sql, SqlVoidCall action)
            throws SQLException {
        observe(type, methodName, paramCount, sql, () -> {
            action.run();
            return null;
        });
    }

    /** Records the finished call. Never throws, so the application always sees the delegate's own outcome. */
    private void finish(CaptureSession.Observation call, String type, String methodName, int paramCount,
                        NormalizedSql sql, Throwable failure, boolean release) {
        ScreeEvent event;
        try {
            long end = capture.now();
            if (release && (failure != null ? returned.get() : !returned.compareAndSet(false, true))) {
                capture.cancel(call); // repeated close of an already returned lease
                return;
            }
            long eventId = capture.nextEventId();
            long start = call.start();
            long duration = end - start;
            String outcome = failure == null ? "SUCCESS" : "FAILURE";
            var error = CaptureSession.safeError(failure);
            event = switch (type) {
                case "JDBC_EXECUTE" -> new JdbcExecuteEvent(
                        ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                        call.threadId(), call.requestId(), call.transactionId(), poolName, id, methodName,
                        acquiredRequestId, acquiredTransactionId,
                        sql == null ? null : sql.fingerprint(),
                        capture.templateFor(sql),
                        sql == null ? null : sql.kind().name(),
                        outcome, error, traceSite || failure != null ? CallSiteResolver.diagnosticSite() : null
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
        } catch (Throwable measurementFailure) {
            capture.abandon(call);
            return;
        }
        capture.record(call, event, release && failure == null ? -1 : 0);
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
