package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.LeaseAcquireEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Supplier;

/** Install directly above the target pool, below any lazy connection proxy. */
public final class InstrumentedDataSource extends DelegatingDataSource {
    private final String poolName;
    private final Supplier<CaptureSession> sessionSupplier;

    public InstrumentedDataSource(DataSource delegate, String poolName, CaptureSession capture) {
        this(delegate, poolName, () -> capture);
    }

    public InstrumentedDataSource(DataSource delegate, String poolName, CaptureController controller) {
        this(delegate, poolName, Objects.requireNonNull(controller, "controller")::current);
    }

    public InstrumentedDataSource(DataSource delegate, String poolName, Supplier<CaptureSession> sessionSupplier) {
        super(delegate);
        this.poolName = poolName;
        this.sessionSupplier = Objects.requireNonNull(sessionSupplier, "sessionSupplier");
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
        CaptureSession capture = sessionSupplier.get();
        if (capture == null) {
            return delegate.get();
        }
        long attemptId = capture.id();
        CaptureSession.Observation call = capture.begin();
        if (call == null) {
            return delegate.get();
        }
        Connection raw;
        try {
            raw = delegate.get();
        } catch (SQLException | RuntimeException | Error original) {
            boolean recorded = false;
            try {
                long end = capture.now();
                capture.record(call, new LeaseAcquireEvent(
                        ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                        "LEASE_ACQUIRE", call.start(), end, end - call.start(),
                        call.threadId(), call.requestId(), call.transactionId(),
                        poolName, attemptId, null, "FAILURE", null, null,
                        CaptureSession.safeError(original)
                ), 0);
                recorded = true;
            } finally {
                if (!recorded) {
                    capture.cancel(call);
                }
            }
            throw original;
        }
        boolean recorded = false;
        try {
            long end = capture.now();
            long leaseId = capture.id();
            OptionalLong sessionId = DbSessionIdResolver.read(raw);
            Connection wrapped = JdbcLease.wrap(raw, capture, poolName, leaseId, call, end);
            capture.record(call, new LeaseAcquireEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                    "LEASE_ACQUIRE", call.start(), end, end - call.start(),
                    call.threadId(), call.requestId(), call.transactionId(),
                    poolName, attemptId, leaseId, "SUCCESS",
                    sessionId.isPresent() ? "AVAILABLE" : "UNAVAILABLE",
                    sessionId.isPresent() ? sessionId.getAsLong() : null,
                    null
            ), 1);
            recorded = true;
            return wrapped;
        } catch (Throwable failure) {
            if (!recorded) {
                capture.cancel(call);
                try {
                    raw.close();
                } catch (SQLException | RuntimeException suppressed) {
                    failure.addSuppressed(suppressed);
                }
            }
            throw failure;
        }
    }

    @FunctionalInterface
    private interface ConnectionSupplier {
        Connection get() throws SQLException;
    }
}
