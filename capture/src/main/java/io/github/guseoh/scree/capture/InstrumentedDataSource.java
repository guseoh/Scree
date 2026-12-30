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
        CaptureSession capture = CaptureSession.currentOrNull(sessionSupplier);
        CaptureSession.Observation call = capture == null ? null : capture.begin();
        if (call == null) {
            return delegate.get();
        }
        Connection raw;
        try {
            raw = delegate.get();
        } catch (SQLException | RuntimeException | Error original) {
            recordFailedAcquire(capture, call, original);
            throw original;
        }
        return wrapAndRecord(capture, call, raw);
    }

    private void recordFailedAcquire(CaptureSession capture, CaptureSession.Observation call, Throwable original) {
        LeaseAcquireEvent event;
        try {
            long end = capture.now();
            event = new LeaseAcquireEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                    "LEASE_ACQUIRE", call.start(), end, end - call.start(),
                    call.threadId(), call.requestId(), call.transactionId(),
                    poolName, capture.id(), null, "FAILURE", null, null,
                    CaptureSession.safeError(original), CallSiteResolver.diagnosticSite()
            );
        } catch (Throwable measurementFailure) {
            capture.abandon(call);
            return;
        }
        capture.record(call, event, 0);
    }

    /** Never throws: when the lease cannot be measured the application gets the pool's own connection. */
    private Connection wrapAndRecord(CaptureSession capture, CaptureSession.Observation call, Connection raw) {
        Connection wrapped;
        LeaseAcquireEvent event;
        try {
            long end = capture.now();
            long attemptId = capture.id();
            long leaseId = capture.id();
            OptionalLong sessionId = DbSessionIdResolver.read(raw);
            boolean traceSite = capture.sampleCallSite();
            wrapped = JdbcLease.wrap(raw, capture, poolName, leaseId, call, end, traceSite);
            event = new LeaseAcquireEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                    "LEASE_ACQUIRE", call.start(), end, end - call.start(),
                    call.threadId(), call.requestId(), call.transactionId(),
                    poolName, attemptId, leaseId, "SUCCESS",
                    sessionId.isPresent() ? "AVAILABLE" : "UNAVAILABLE",
                    sessionId.isPresent() ? sessionId.getAsLong() : null,
                    null, traceSite ? CallSiteResolver.diagnosticSite() : null
            );
        } catch (Throwable measurementFailure) {
            capture.abandon(call);
            return raw;
        }
        capture.record(call, event, 1);
        return wrapped;
    }

    @FunctionalInterface
    private interface ConnectionSupplier {
        Connection get() throws SQLException;
    }
}
