package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.LockPollSampleEvent;
import io.github.guseoh.scree.core.event.LockWaitObservedEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Periodically queries MySQL 8.4 Performance Schema lock wait tables over a dedicated
 * monitoring connection (never sharing the application HikariCP pool).
 * Polling failures are isolated and recorded as FAILURE samples without impacting app JDBC calls.
 */
public final class MySqlLockPoller implements LockPoller {
    public static final int DEFAULT_INTERVAL_MS = 50;
    public static final int MIN_INTERVAL_MS = 20;
    public static final int MAX_INTERVAL_MS = 500;

    static final String LOCK_WAIT_QUERY = """
            SELECT
              w.REQUESTING_ENGINE_TRANSACTION_ID AS waiter_trx_id,
              w.BLOCKING_ENGINE_TRANSACTION_ID   AS blocker_trx_id,
              wt.PROCESSLIST_ID                  AS waiter_conn_id,
              bt.PROCESSLIST_ID                  AS blocker_conn_id,
              wt.THREAD_ID                       AS waiter_thread_id,
              bt.THREAD_ID                       AS blocker_thread_id,
              wl.OBJECT_SCHEMA                   AS lock_schema,
              wl.OBJECT_NAME                     AS lock_table,
              wl.INDEX_NAME                      AS lock_index,
              wl.LOCK_TYPE                       AS lock_type,
              wl.LOCK_MODE                       AS lock_mode,
              wl.LOCK_STATUS                     AS lock_status
            FROM performance_schema.data_lock_waits w
            LEFT JOIN performance_schema.data_locks wl
              ON w.REQUESTING_ENGINE_LOCK_ID = wl.ENGINE_LOCK_ID AND w.ENGINE = wl.ENGINE
            JOIN performance_schema.threads wt    ON w.REQUESTING_THREAD_ID = wt.THREAD_ID
            JOIN performance_schema.threads bt    ON w.BLOCKING_THREAD_ID = bt.THREAD_ID
            """;

    private final CaptureSession capture;
    private final MonitorConnectionFactory connectionFactory;
    private final int intervalMs;
    private final AtomicBoolean running = new AtomicBoolean();
    private final Object connLock = new Object();

    private Connection monitorConnection;
    private volatile Statement activeStatement;
    private volatile Thread pollThread;

    public MySqlLockPoller(CaptureSession capture, MonitorConnectionFactory connectionFactory, int intervalMs) {
        this.capture = Objects.requireNonNull(capture, "capture");
        this.connectionFactory = Objects.requireNonNull(connectionFactory, "connectionFactory");
        this.intervalMs = clampInterval(intervalMs);
    }

    public static int clampInterval(int intervalMs) {
        if (intervalMs <= 0) {
            return DEFAULT_INTERVAL_MS;
        }
        return Math.max(MIN_INTERVAL_MS, Math.min(MAX_INTERVAL_MS, intervalMs));
    }

    public int intervalMs() {
        return intervalMs;
    }

    public void start() {
        if (running.compareAndSet(false, true)) {
            pollThread = Thread.ofPlatform().daemon().name("scree-lock-poll-" + capture.captureId())
                    .start(this::runLoop);
        }
    }

    /** Executes one poll cycle and emits LOCK_POLL_SAMPLE plus any LOCK_WAIT_OBSERVED rows. */
    public int pollOnce() {
        long pollId = capture.nextPollId();
        long start = capture.now();
        List<LockRow> rows = new ArrayList<>();
        Throwable failure = null;

        synchronized (connLock) {
            try {
                Connection conn = ensureConnection();
                try (PreparedStatement ps = conn.prepareStatement(LOCK_WAIT_QUERY)) {
                    activeStatement = ps;
                    ps.setQueryTimeout(Math.max(1, intervalMs / 100 + 1));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            long waiterConnId = rs.getLong("waiter_conn_id");
                            boolean waiterNull = rs.wasNull();
                            long blockerConnId = rs.getLong("blocker_conn_id");
                            boolean blockerNull = rs.wasNull();
                            if (waiterNull || waiterConnId <= 0 || blockerNull || blockerConnId <= 0) {
                                // Skip internal background threads without a client PROCESSLIST_ID
                                continue;
                            }
                            rows.add(new LockRow(
                                    waiterConnId,
                                    blockerConnId,
                                    readNullableLong(rs, "waiter_thread_id"),
                                    readNullableLong(rs, "blocker_thread_id"),
                                    rs.getString("waiter_trx_id"),
                                    rs.getString("blocker_trx_id"),
                                    rs.getString("lock_schema"),
                                    rs.getString("lock_table"),
                                    rs.getString("lock_index"),
                                    rs.getString("lock_type"),
                                    rs.getString("lock_mode"),
                                    rs.getString("lock_status")
                            ));
                        }
                    } finally {
                        activeStatement = null;
                    }
                }
            } catch (SQLException | RuntimeException ex) {
                activeStatement = null;
                failure = ex;
                closeConnectionQuietly();
            }
        }

        long end = capture.now();
        long duration = end - start;
        String outcome = failure == null ? "SUCCESS" : "FAILURE";
        capture.recordBackgroundEvent(new LockPollSampleEvent(
                ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                "LOCK_POLL_SAMPLE", start, end, duration,
                pollId, rows.size(), outcome, CaptureSession.safeError(failure)
        ));
        for (LockRow row : rows) {
            capture.recordBackgroundEvent(new LockWaitObservedEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                    "LOCK_WAIT_OBSERVED", start, end, duration,
                    pollId, row.waiterConnId(), row.blockerConnId(),
                    row.waiterThreadId(), row.blockerThreadId(),
                    row.waiterTrxId(), row.blockerTrxId(),
                    row.lockSchema(), row.lockTable(), row.lockIndex(),
                    row.lockType(), row.lockMode(), row.lockStatus()
            ));
        }
        return rows.size();
    }

    private Connection ensureConnection() throws SQLException {
        if (monitorConnection == null || monitorConnection.isClosed()) {
            Connection opened = connectionFactory.open();
            try {
                opened.setAutoCommit(true);
            } catch (SQLException ignored) {
                // Some drivers or test stubs may not support setAutoCommit.
            }
            try {
                opened.setReadOnly(true);
            } catch (SQLException ignored) {
                // Some drivers or test stubs may not support setReadOnly.
            }
            monitorConnection = opened;
        }
        return monitorConnection;
    }

    private void runLoop() {
        try {
            while (running.get()) {
                try {
                    pollOnce();
                } catch (RuntimeException | Error failure) {
                    capture.observationFailed(); // keep polling; one lost sample must not end lock observation
                }
                if (!running.get()) {
                    return;
                }
                try {
                    Thread.sleep(intervalMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        } finally {
            synchronized (connLock) {
                closeConnectionQuietly();
            }
        }
    }

    private void closeConnectionQuietly() {
        Connection conn = monitorConnection;
        monitorConnection = null;
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException | RuntimeException ignored) {
                // Best-effort close on monitor connection.
            }
        }
    }

    @Override
    public void close() {
        running.set(false);
        Statement stmt = activeStatement;
        if (stmt != null) {
            try {
                stmt.cancel();
            } catch (SQLException | RuntimeException ignored) {
                // Best-effort cancellation to unblock in-flight JDBC query.
            }
        }
        Thread thread = pollThread;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(2_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        // Only lock connLock if poll thread has exited; otherwise pollThread cleans up in its finally block.
        if (thread == null || !thread.isAlive()) {
            synchronized (connLock) {
                closeConnectionQuietly();
            }
        }
    }

    private static Long readNullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    @FunctionalInterface
    public interface MonitorConnectionFactory {
        Connection open() throws SQLException;
    }

    private record LockRow(
            long waiterConnId,
            long blockerConnId,
            Long waiterThreadId,
            Long blockerThreadId,
            String waiterTrxId,
            String blockerTrxId,
            String lockSchema,
            String lockTable,
            String lockIndex,
            String lockType,
            String lockMode,
            String lockStatus
    ) {}
}
