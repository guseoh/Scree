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
 * Periodically queries PostgreSQL pg_stat_activity / pg_blocking_pids / pg_locks over a dedicated
 * monitoring connection (never sharing the application HikariCP pool) and emits standard
 * LOCK_POLL_SAMPLE and LOCK_WAIT_OBSERVED events using backend PIDs as physical session IDs.
 */
public final class PostgresLockPoller implements LockPoller {
    static final String LOCK_WAIT_QUERY = """
            SELECT
              w.pid::bigint                                     AS waiter_conn_id,
              b.pid::bigint                                     AS blocker_conn_id,
              w.pid::bigint                                     AS waiter_thread_id,
              b.pid::bigint                                     AS blocker_thread_id,
              COALESCE(wl.virtualtransaction, w.backend_xid::text) AS waiter_trx_id,
              COALESCE(bl.virtualtransaction, b.backend_xid::text) AS blocker_trx_id,
              n.nspname                                         AS lock_schema,
              c.relname                                         AS lock_table,
              NULL::text                                        AS lock_index,
              wl.locktype                                       AS lock_type,
              wl.mode                                           AS lock_mode,
              'WAITING'::text                                   AS lock_status
            FROM pg_stat_activity w
            CROSS JOIN LATERAL unnest(pg_blocking_pids(w.pid)) AS blocker_pid
            JOIN pg_stat_activity b ON b.pid = blocker_pid
            LEFT JOIN pg_locks wl ON wl.pid = w.pid AND NOT wl.granted
            LEFT JOIN pg_locks bl ON bl.pid = b.pid AND bl.granted
              AND bl.locktype = wl.locktype
              AND bl.database IS NOT DISTINCT FROM wl.database
              AND bl.relation IS NOT DISTINCT FROM wl.relation
              AND bl.page IS NOT DISTINCT FROM wl.page
              AND bl.tuple IS NOT DISTINCT FROM wl.tuple
              AND bl.transactionid IS NOT DISTINCT FROM wl.transactionid
            LEFT JOIN pg_class c ON c.oid = wl.relation
            LEFT JOIN pg_namespace n ON n.oid = c.relnamespace
            """;

    private final CaptureSession capture;
    private final MySqlLockPoller.MonitorConnectionFactory connectionFactory;
    private final int intervalMs;
    private final AtomicBoolean running = new AtomicBoolean();
    private final Object connLock = new Object();

    private Connection monitorConnection;
    private volatile Statement activeStatement;
    private volatile Thread pollThread;

    public PostgresLockPoller(CaptureSession capture,
                              MySqlLockPoller.MonitorConnectionFactory connectionFactory,
                              int intervalMs) {
        this.capture = Objects.requireNonNull(capture, "capture");
        this.connectionFactory = Objects.requireNonNull(connectionFactory, "connectionFactory");
        this.intervalMs = MySqlLockPoller.clampInterval(intervalMs);
    }

    @Override
    public int intervalMs() {
        return intervalMs;
    }

    @Override
    public void start() {
        if (running.compareAndSet(false, true)) {
            pollThread = Thread.ofPlatform().daemon().name("scree-pg-lock-poll-" + capture.captureId())
                    .start(this::runLoop);
        }
    }

    @Override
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
                // Best effort
            }
            try {
                opened.setReadOnly(true);
            } catch (SQLException ignored) {
                // Best effort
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
                // Best effort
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
                // Best effort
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
