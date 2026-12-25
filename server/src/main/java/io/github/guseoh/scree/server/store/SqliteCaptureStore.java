package io.github.guseoh.scree.server.store;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.CompareEngine;
import io.github.guseoh.scree.analyzer.LockCorrelationEngine.LockContentionView;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.AcquireAttemptRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.AttributionBreakdown;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureOverview;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureRunRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.ConnectionLeaseRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.HttpRequestRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LockPollSampleRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LockWaitEdgeRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.PhysicalSessionRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.RouteSummary;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.SqlHotspotRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.TransactionRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;
import io.github.guseoh.scree.analyzer.model.CompareReport;
import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.HttpRequestEvent;
import io.github.guseoh.scree.core.event.JdbcCommitEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.JdbcOtherEvent;
import io.github.guseoh.scree.core.event.JdbcRollbackEvent;
import io.github.guseoh.scree.core.event.LeaseAcquireEvent;
import io.github.guseoh.scree.core.event.LeaseReleaseEvent;
import io.github.guseoh.scree.core.event.LockPollSampleEvent;
import io.github.guseoh.scree.core.event.LockWaitObservedEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.event.TxBoundaryEvent;
import io.github.guseoh.scree.server.store.StoreModels.CaptureSummaryView;
import io.github.guseoh.scree.server.store.StoreModels.FailedAcquireView;
import io.github.guseoh.scree.server.store.StoreModels.IngestCheckpoint;
import io.github.guseoh.scree.server.store.StoreModels.LeaseDetailView;
import io.github.guseoh.scree.server.store.StoreModels.PollGapView;
import io.github.guseoh.scree.server.store.StoreModels.SqlHotspotView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineLaneView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineLeaseView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineSliceView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineView;
import io.github.guseoh.scree.server.store.StoreModels.TransactionSummary;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;

/**
 * Embedded SQLite WAL implementation of CaptureStore.
 * Uses one dedicated writer connection (serialized under writerLock) and a separate pool of
 * query-only reader connections so live batch ingestion and UI queries run concurrently.
 */
public final class SqliteCaptureStore implements CaptureStore {
    private static final double NANOS_PER_MS = 1_000_000.0;
    private static final JsonMapper JSON = new JsonMapper();

    private final Path dbPath;
    private final String jdbcUrl;
    private final int readerPoolSize;
    private final Object writerLock = new Object();
    private Connection writer;
    private ArrayBlockingQueue<Connection> readerPool;
    private List<Connection> allReaders = List.of();
    private volatile boolean initialized;

    public SqliteCaptureStore(Path dbPath) {
        this(dbPath, 4);
    }

    public SqliteCaptureStore(Path dbPath, int readerPoolSize) {
        this.dbPath = Objects.requireNonNull(dbPath, "dbPath").toAbsolutePath();
        this.jdbcUrl = "jdbc:sqlite:" + this.dbPath;
        this.readerPoolSize = Math.max(1, readerPoolSize);
    }

    @Override
    public void initialize() {
        synchronized (writerLock) {
            if (initialized) {
                return;
            }
            try {
                if (dbPath.getParent() != null) {
                    Files.createDirectories(dbPath.getParent());
                }
                writer = DriverManager.getConnection(jdbcUrl);
                applyWriterPragmas(writer);
                createSchemaAndIndexes(writer);

                List<Connection> created = new ArrayList<>(readerPoolSize);
                ArrayBlockingQueue<Connection> pool = new ArrayBlockingQueue<>(readerPoolSize);
                for (int i = 0; i < readerPoolSize; i++) {
                    Connection reader = DriverManager.getConnection(jdbcUrl);
                    applyReaderPragmas(reader);
                    created.add(reader);
                    pool.add(reader);
                }
                allReaders = List.copyOf(created);
                readerPool = pool;
                initialized = true;
            } catch (IOException | SQLException e) {
                close();
                throw new IllegalStateException("Failed to initialize SQLite WAL capture store at " + dbPath, e);
            }
        }
    }

    private static void applyWriterPragmas(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode = WAL");
            stmt.execute("PRAGMA synchronous = NORMAL");
            stmt.execute("PRAGMA busy_timeout = 5000");
            stmt.execute("PRAGMA foreign_keys = ON");
            stmt.execute("PRAGMA cache_size = -64000");
            stmt.execute("PRAGMA temp_store = MEMORY");
        }
    }

    private static void applyReaderPragmas(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA busy_timeout = 5000");
            stmt.execute("PRAGMA query_only = ON");
            stmt.execute("PRAGMA foreign_keys = ON");
        }
    }

    public String journalMode() {
        return withReader(conn -> {
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("PRAGMA journal_mode")) {
                return rs.next() ? rs.getString(1) : "";
            }
        });
    }

    private static void createSchemaAndIndexes(Connection conn) throws SQLException {
        String[] ddl = {
                """
                CREATE TABLE IF NOT EXISTS capture_runs (
                  capture_id            TEXT PRIMARY KEY,
                  label                 TEXT NOT NULL,
                  tags_json             TEXT NOT NULL DEFAULT '[]',
                  schema_version        INTEGER NOT NULL,
                  utc_anchor            TEXT NOT NULL,
                  duration_nanos        INTEGER NOT NULL DEFAULT 0,
                  status                TEXT NOT NULL,
                  completeness          TEXT NOT NULL,
                  observed_events       INTEGER NOT NULL DEFAULT 0,
                  written_events        INTEGER NOT NULL DEFAULT 0,
                  dropped_events        INTEGER NOT NULL DEFAULT 0,
                  open_leases           INTEGER NOT NULL DEFAULT 0,
                  writer_failed         INTEGER NOT NULL DEFAULT 0,
                  drain_timed_out       INTEGER NOT NULL DEFAULT 0,
                  sql_fingerprint_mode  TEXT NOT NULL,
                  lock_poll_interval_ms INTEGER,
                  pool_name             TEXT,
                  max_pool_size         INTEGER,
                  mysql_server_version  TEXT,
                  events_path           TEXT NOT NULL,
                  created_at            TEXT NOT NULL,
                  updated_at            TEXT NOT NULL
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS ingest_checkpoints (
                  capture_id    TEXT PRIMARY KEY REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  byte_offset   INTEGER NOT NULL DEFAULT 0,
                  last_event_id INTEGER NOT NULL DEFAULT 0,
                  updated_at    TEXT NOT NULL
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS http_requests (
                  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  request_id         INTEGER NOT NULL,
                  http_method        TEXT NOT NULL,
                  route_template     TEXT,
                  http_status        INTEGER,
                  outcome            TEXT NOT NULL,
                  jvm_thread_id      INTEGER,
                  start_offset_nanos INTEGER NOT NULL,
                  end_offset_nanos   INTEGER NOT NULL,
                  duration_nanos     INTEGER NOT NULL,
                  error_class        TEXT,
                  PRIMARY KEY (capture_id, request_id)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS transactions (
                  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  transaction_id     INTEGER NOT NULL,
                  request_id         INTEGER,
                  manager_type       TEXT NOT NULL,
                  outcome            TEXT NOT NULL,
                  ambiguous          INTEGER NOT NULL DEFAULT 0,
                  start_offset_nanos INTEGER NOT NULL,
                  end_offset_nanos   INTEGER NOT NULL,
                  duration_nanos     INTEGER NOT NULL,
                  PRIMARY KEY (capture_id, transaction_id)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS physical_sessions (
                  capture_id          TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  mysql_connection_id INTEGER NOT NULL,
                  slot_index          INTEGER NOT NULL,
                  lease_count         INTEGER NOT NULL DEFAULT 0,
                  total_lease_nanos   INTEGER NOT NULL DEFAULT 0,
                  PRIMARY KEY (capture_id, mysql_connection_id)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS acquire_attempts (
                  capture_id          TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  acquire_attempt_id  INTEGER NOT NULL,
                  request_id          INTEGER,
                  transaction_id      INTEGER,
                  lease_id            INTEGER,
                  pool_name           TEXT,
                  outcome             TEXT NOT NULL,
                  error_class         TEXT,
                  sql_state           TEXT,
                  vendor_code         INTEGER,
                  start_offset_nanos  INTEGER NOT NULL,
                  end_offset_nanos    INTEGER NOT NULL,
                  wait_duration_nanos INTEGER NOT NULL,
                  PRIMARY KEY (capture_id, acquire_attempt_id)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS connection_leases (
                  capture_id              TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  lease_id                INTEGER NOT NULL,
                  acquire_attempt_id      INTEGER NOT NULL,
                  mysql_connection_id     INTEGER,
                  mysql_session_status    TEXT NOT NULL,
                  acquired_request_id     INTEGER,
                  acquired_transaction_id INTEGER,
                  route_template          TEXT,
                  lease_status            TEXT NOT NULL,
                  has_overlapping_events  INTEGER NOT NULL DEFAULT 0,
                  osiv_extended           INTEGER NOT NULL DEFAULT 0,
                  has_lock_wait           INTEGER NOT NULL DEFAULT 0,
                  start_offset_nanos      INTEGER NOT NULL,
                  end_offset_nanos        INTEGER NOT NULL,
                  duration_nanos          INTEGER NOT NULL,
                  PRIMARY KEY (capture_id, lease_id)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS sql_fingerprints (
                  capture_id               TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  sql_fingerprint          TEXT NOT NULL,
                  sql_template             TEXT,
                  sql_kind                 TEXT NOT NULL,
                  execution_count          INTEGER NOT NULL DEFAULT 0,
                  total_duration_nanos     INTEGER NOT NULL DEFAULT 0,
                  p95_duration_nanos       INTEGER NOT NULL DEFAULT 0,
                  max_per_lease_repeat     INTEGER NOT NULL DEFAULT 0,
                  n_plus_one_suspicion_cnt INTEGER NOT NULL DEFAULT 0,
                  PRIMARY KEY (capture_id, sql_fingerprint)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS jdbc_operations (
                  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  event_id           INTEGER NOT NULL,
                  lease_id           INTEGER NOT NULL,
                  request_id         INTEGER,
                  transaction_id     INTEGER,
                  sql_fingerprint    TEXT,
                  sql_template       TEXT,
                  sql_kind           TEXT,
                  category           TEXT NOT NULL,
                  jdbc_method        TEXT NOT NULL,
                  rollback_scope     TEXT,
                  outcome            TEXT NOT NULL,
                  error_class        TEXT,
                  sql_state          TEXT,
                  vendor_code        INTEGER,
                  start_offset_nanos INTEGER NOT NULL,
                  end_offset_nanos   INTEGER NOT NULL,
                  duration_nanos     INTEGER NOT NULL,
                  PRIMARY KEY (capture_id, event_id)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS lease_time_slices (
                  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  lease_id           INTEGER NOT NULL,
                  slice_order        INTEGER NOT NULL,
                  attribution        TEXT NOT NULL,
                  source_event_id    INTEGER,
                  start_offset_nanos INTEGER NOT NULL,
                  end_offset_nanos   INTEGER NOT NULL,
                  duration_nanos     INTEGER NOT NULL,
                  PRIMARY KEY (capture_id, lease_id, slice_order)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS lock_poll_samples (
                  capture_id         TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  poll_id            INTEGER NOT NULL,
                  start_offset_nanos INTEGER NOT NULL,
                  end_offset_nanos   INTEGER NOT NULL,
                  duration_nanos     INTEGER NOT NULL,
                  wait_row_count     INTEGER NOT NULL DEFAULT 0,
                  poll_gap_before    INTEGER NOT NULL DEFAULT 0,
                  outcome            TEXT NOT NULL,
                  PRIMARY KEY (capture_id, poll_id)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS lock_wait_edges (
                  capture_id             TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  edge_id                INTEGER NOT NULL,
                  poll_id                INTEGER NOT NULL,
                  waiter_conn_id         INTEGER NOT NULL,
                  blocker_conn_id        INTEGER NOT NULL,
                  waiter_thread_id       INTEGER,
                  blocker_thread_id      INTEGER,
                  waiter_trx_id          TEXT,
                  blocker_trx_id         TEXT,
                  waiter_lease_id        INTEGER,
                  blocker_lease_id       INTEGER,
                  waiter_mapping_status  TEXT NOT NULL,
                  blocker_mapping_status TEXT NOT NULL,
                  lock_schema            TEXT,
                  lock_table             TEXT,
                  lock_index             TEXT,
                  lock_type              TEXT,
                  lock_mode              TEXT,
                  lock_status            TEXT,
                  PRIMARY KEY (capture_id, edge_id)
                )
                """,
                "CREATE INDEX IF NOT EXISTS idx_leases_time ON connection_leases (capture_id, start_offset_nanos, end_offset_nanos)",
                "CREATE INDEX IF NOT EXISTS idx_leases_session_time ON connection_leases (capture_id, mysql_connection_id, start_offset_nanos)",
                "CREATE INDEX IF NOT EXISTS idx_leases_route ON connection_leases (capture_id, route_template, start_offset_nanos)",
                "CREATE INDEX IF NOT EXISTS idx_acquire_outcome_time ON acquire_attempts (capture_id, outcome, start_offset_nanos)",
                "CREATE INDEX IF NOT EXISTS idx_jdbc_ops_lease_time ON jdbc_operations (capture_id, lease_id, start_offset_nanos)",
                "CREATE INDEX IF NOT EXISTS idx_jdbc_ops_fingerprint ON jdbc_operations (capture_id, sql_fingerprint)",
                "CREATE INDEX IF NOT EXISTS idx_lock_edges_poll ON lock_wait_edges (capture_id, poll_id)",
                "CREATE INDEX IF NOT EXISTS idx_lock_edges_waiter ON lock_wait_edges (capture_id, waiter_lease_id)",
                "CREATE INDEX IF NOT EXISTS idx_lock_edges_blocker ON lock_wait_edges (capture_id, blocker_lease_id)"
        };
        try (Statement stmt = conn.createStatement()) {
            for (String sql : ddl) {
                stmt.execute(sql);
            }
        }
    }

    @Override
    public void upsertCaptureStart(CaptureStartEvent event, Path eventsPath) {
        String now = Instant.now().toString();
        withWriterTx(conn -> {
            String sql = """
                    INSERT INTO capture_runs (
                      capture_id, label, tags_json, schema_version, utc_anchor, status, completeness,
                      sql_fingerprint_mode, lock_poll_interval_ms, pool_name, max_pool_size,
                      events_path, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, 'CAPTURING', 'INCOMPLETE', ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(capture_id) DO UPDATE SET
                      label = excluded.label,
                      tags_json = excluded.tags_json,
                      schema_version = excluded.schema_version,
                      utc_anchor = excluded.utc_anchor,
                      sql_fingerprint_mode = excluded.sql_fingerprint_mode,
                      lock_poll_interval_ms = excluded.lock_poll_interval_ms,
                      pool_name = excluded.pool_name,
                      max_pool_size = excluded.max_pool_size,
                      events_path = excluded.events_path,
                      updated_at = excluded.updated_at
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, event.captureId());
                ps.setString(2, event.label());
                ps.setString(3, JSON.writeValueAsString(event.tags()));
                ps.setInt(4, event.schemaVersion());
                ps.setString(5, event.utcAnchor() == null ? "" : event.utcAnchor());
                ps.setString(6, event.sqlFingerprintMode() == null ? "OFF" : event.sqlFingerprintMode());
                setNullableInt(ps, 7, event.lockPollIntervalMs());
                setNullableString(ps, 8, event.poolName());
                setNullableInt(ps, 9, event.maxPoolSize());
                ps.setString(10, eventsPath.toAbsolutePath().toString());
                ps.setString(11, now);
                ps.setString(12, now);
                ps.executeUpdate();
            }
        });
    }

    @Override
    public void saveIngestBatch(String captureId, List<ScreeEvent> events, long nextByteOffset, long lastEventId) {
        String now = Instant.now().toString();
        withWriterTx(conn -> {
            ensureCaptureRunExists(conn, captureId, now);
            try (PreparedStatement reqPs = conn.prepareStatement("""
                    INSERT OR IGNORE INTO http_requests (
                      capture_id, request_id, http_method, route_template, http_status, outcome,
                      jvm_thread_id, start_offset_nanos, end_offset_nanos, duration_nanos, error_class
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """);
                 PreparedStatement acqPs = conn.prepareStatement("""
                    INSERT OR IGNORE INTO acquire_attempts (
                      capture_id, acquire_attempt_id, request_id, transaction_id, lease_id, pool_name,
                      outcome, error_class, sql_state, vendor_code,
                      start_offset_nanos, end_offset_nanos, wait_duration_nanos
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """);
                 PreparedStatement opPs = conn.prepareStatement("""
                    INSERT OR IGNORE INTO jdbc_operations (
                      capture_id, event_id, lease_id, request_id, transaction_id,
                      sql_fingerprint, sql_template, sql_kind, category, jdbc_method, rollback_scope,
                      outcome, error_class, sql_state, vendor_code,
                      start_offset_nanos, end_offset_nanos, duration_nanos
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """);
                 PreparedStatement pollPs = conn.prepareStatement("""
                    INSERT OR IGNORE INTO lock_poll_samples (
                      capture_id, poll_id, start_offset_nanos, end_offset_nanos, duration_nanos,
                      wait_row_count, poll_gap_before, outcome
                    ) VALUES (?, ?, ?, ?, ?, ?, 0, ?)
                    """);
                 PreparedStatement lockPs = conn.prepareStatement("""
                    INSERT OR IGNORE INTO lock_wait_edges (
                      capture_id, edge_id, poll_id, waiter_conn_id, blocker_conn_id,
                      waiter_thread_id, blocker_thread_id, waiter_trx_id, blocker_trx_id,
                      waiter_lease_id, blocker_lease_id, waiter_mapping_status, blocker_mapping_status,
                      lock_schema, lock_table, lock_index, lock_type, lock_mode, lock_status
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, 'UNMATCHED', 'UNMATCHED', ?, ?, ?, ?, ?, ?)
                    """)) {
                for (ScreeEvent event : events) {
                    switch (event) {
                        case HttpRequestEvent h -> {
                            if (h.requestId() != null) {
                                reqPs.setString(1, captureId);
                                reqPs.setLong(2, h.requestId());
                                reqPs.setString(3, h.httpMethod());
                                setNullableString(reqPs, 4, h.route());
                                reqPs.setInt(5, h.httpStatus());
                                reqPs.setString(6, h.outcome());
                                reqPs.setLong(7, h.jvmThreadId());
                                reqPs.setLong(8, h.startOffsetNanos());
                                reqPs.setLong(9, h.endOffsetNanos());
                                reqPs.setLong(10, h.durationNanos());
                                setNullableString(reqPs, 11, h.error() == null ? null : h.error().exceptionClass());
                                reqPs.addBatch();
                            }
                        }
                        case LeaseAcquireEvent a -> {
                            acqPs.setString(1, captureId);
                            acqPs.setLong(2, a.acquireAttemptId());
                            setNullableLong(acqPs, 3, a.requestId());
                            setNullableLong(acqPs, 4, a.transactionId());
                            setNullableLong(acqPs, 5, a.leaseId());
                            setNullableString(acqPs, 6, a.poolName());
                            acqPs.setString(7, a.outcome());
                            setNullableString(acqPs, 8, a.error() == null ? null : a.error().exceptionClass());
                            setNullableString(acqPs, 9, a.error() == null ? null : a.error().sqlState());
                            setNullableInt(acqPs, 10, a.error() == null ? null : a.error().vendorCode());
                            acqPs.setLong(11, a.startOffsetNanos());
                            acqPs.setLong(12, a.endOffsetNanos());
                            acqPs.setLong(13, a.durationNanos());
                            acqPs.addBatch();
                        }
                        case JdbcExecuteEvent ex -> addOpBatch(opPs, captureId, ex.eventId(), ex.leaseId(),
                                ex.requestId(), ex.transactionId(), ex.sqlFingerprint(), ex.sqlTemplate(), ex.sqlKind(),
                                "JDBC_EXECUTE", ex.jdbcMethod(), null, ex.outcome(),
                                ex.error() == null ? null : ex.error().exceptionClass(),
                                ex.error() == null ? null : ex.error().sqlState(),
                                ex.error() == null ? null : ex.error().vendorCode(),
                                ex.startOffsetNanos(), ex.endOffsetNanos(), ex.durationNanos());
                        case JdbcCommitEvent c -> addOpBatch(opPs, captureId, c.eventId(), c.leaseId(),
                                c.requestId(), c.transactionId(), null, null, null,
                                "JDBC_COMMIT", c.jdbcMethod(), null, c.outcome(),
                                c.error() == null ? null : c.error().exceptionClass(),
                                c.error() == null ? null : c.error().sqlState(),
                                c.error() == null ? null : c.error().vendorCode(),
                                c.startOffsetNanos(), c.endOffsetNanos(), c.durationNanos());
                        case JdbcRollbackEvent r -> addOpBatch(opPs, captureId, r.eventId(), r.leaseId(),
                                r.requestId(), r.transactionId(), null, null, null,
                                "JDBC_ROLLBACK", r.jdbcMethod(), r.rollbackScope(), r.outcome(),
                                r.error() == null ? null : r.error().exceptionClass(),
                                r.error() == null ? null : r.error().sqlState(),
                                r.error() == null ? null : r.error().vendorCode(),
                                r.startOffsetNanos(), r.endOffsetNanos(), r.durationNanos());
                        case JdbcOtherEvent o -> addOpBatch(opPs, captureId, o.eventId(), o.leaseId(),
                                o.requestId(), o.transactionId(), null, null, null,
                                "JDBC_OTHER", o.jdbcMethod(), null, o.outcome(),
                                o.error() == null ? null : o.error().exceptionClass(),
                                o.error() == null ? null : o.error().sqlState(),
                                o.error() == null ? null : o.error().vendorCode(),
                                o.startOffsetNanos(), o.endOffsetNanos(), o.durationNanos());
                        case LeaseReleaseEvent rel -> addOpBatch(opPs, captureId, rel.eventId(), rel.leaseId(),
                                rel.requestId(), rel.transactionId(), null, null, null,
                                "LEASE_RELEASE", rel.jdbcMethod(), null, rel.outcome(),
                                rel.error() == null ? null : rel.error().exceptionClass(),
                                rel.error() == null ? null : rel.error().sqlState(),
                                rel.error() == null ? null : rel.error().vendorCode(),
                                rel.startOffsetNanos(), rel.endOffsetNanos(), rel.durationNanos());
                        case LockPollSampleEvent p -> {
                            pollPs.setString(1, captureId);
                            pollPs.setLong(2, p.pollId());
                            pollPs.setLong(3, p.startOffsetNanos());
                            pollPs.setLong(4, p.endOffsetNanos());
                            pollPs.setLong(5, p.durationNanos());
                            pollPs.setInt(6, p.waitRowCount());
                            pollPs.setString(7, p.outcome());
                            pollPs.addBatch();
                        }
                        case CaptureEndEvent end -> updateCaptureEndCounters(conn, captureId, end, now);
                        case CaptureStartEvent ignored -> {}
                        case TxBoundaryEvent ignored -> {}
                        case LockWaitObservedEvent w -> {
                            lockPs.setString(1, captureId);
                            lockPs.setLong(2, w.eventId());
                            lockPs.setLong(3, w.pollId());
                            lockPs.setLong(4, w.waiterConnId());
                            lockPs.setLong(5, w.blockerConnId());
                            setNullableLong(lockPs, 6, w.waiterThreadId());
                            setNullableLong(lockPs, 7, w.blockerThreadId());
                            setNullableString(lockPs, 8, w.waiterTrxId());
                            setNullableString(lockPs, 9, w.blockerTrxId());
                            setNullableString(lockPs, 10, w.lockSchema());
                            setNullableString(lockPs, 11, w.lockTable());
                            setNullableString(lockPs, 12, w.lockIndex());
                            setNullableString(lockPs, 13, w.lockType());
                            setNullableString(lockPs, 14, w.lockMode());
                            setNullableString(lockPs, 15, w.lockStatus());
                            lockPs.addBatch();
                        }
                    }
                }
                reqPs.executeBatch();
                acqPs.executeBatch();
                opPs.executeBatch();
                pollPs.executeBatch();
                lockPs.executeBatch();
            }
            upsertCheckpoint(conn, captureId, nextByteOffset, lastEventId, now);
        });
    }

    @Override
    public void finalizeCapture(String captureId, AnalyzedCapture analyzed, long finalByteOffset, long lastEventId) {
        String now = Instant.now().toString();
        withWriterTx(conn -> {
            CaptureRunRecord run = analyzed.run();
            ensureCaptureRunExists(conn, captureId, now);
            String updateRun = """
                    UPDATE capture_runs SET
                      label = ?, tags_json = ?, schema_version = ?, utc_anchor = ?, duration_nanos = ?,
                      status = ?, completeness = ?, observed_events = ?, written_events = ?,
                      dropped_events = ?, open_leases = ?, writer_failed = ?, drain_timed_out = ?,
                      sql_fingerprint_mode = ?, lock_poll_interval_ms = ?, pool_name = ?,
                      max_pool_size = ?, mysql_server_version = ?, updated_at = ?
                    WHERE capture_id = ?
                    """;
            try (PreparedStatement ps = conn.prepareStatement(updateRun)) {
                ps.setString(1, run.label());
                ps.setString(2, JSON.writeValueAsString(run.tags()));
                ps.setInt(3, run.schemaVersion());
                ps.setString(4, run.utcAnchor());
                ps.setLong(5, run.durationNanos());
                ps.setString(6, run.status());
                ps.setString(7, run.completeness());
                ps.setLong(8, run.observedEvents());
                ps.setLong(9, run.writtenEvents());
                ps.setLong(10, run.droppedEvents());
                ps.setLong(11, run.openLeases());
                ps.setInt(12, run.writerFailed() ? 1 : 0);
                ps.setInt(13, run.drainTimedOut() ? 1 : 0);
                ps.setString(14, run.sqlFingerprintMode());
                setNullableInt(ps, 15, run.lockPollIntervalMs());
                setNullableString(ps, 16, run.poolName());
                setNullableInt(ps, 17, run.maxPoolSize());
                setNullableString(ps, 18, run.mysqlServerVersion());
                ps.setString(19, now);
                ps.setString(20, captureId);
                ps.executeUpdate();
            }

            // Clear child rows for idempotent finalize & clean reindex
            String[] childTables = {
                    "lock_wait_edges", "lock_poll_samples", "lease_time_slices", "jdbc_operations",
                    "sql_fingerprints", "connection_leases", "acquire_attempts", "physical_sessions",
                    "transactions", "http_requests"
            };
            for (String table : childTables) {
                try (PreparedStatement del = conn.prepareStatement("DELETE FROM " + table + " WHERE capture_id = ?")) {
                    del.setString(1, captureId);
                    del.executeUpdate();
                }
            }

            insertAllAnalyzed(conn, captureId, analyzed);
            upsertCheckpoint(conn, captureId, finalByteOffset, lastEventId, now);
        });
    }

    private static void insertAllAnalyzed(Connection conn, String captureId, AnalyzedCapture a) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO http_requests (
                  capture_id, request_id, http_method, route_template, http_status, outcome,
                  jvm_thread_id, start_offset_nanos, end_offset_nanos, duration_nanos, error_class
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (HttpRequestRecord r : a.requests()) {
                ps.setString(1, captureId);
                ps.setLong(2, r.requestId());
                ps.setString(3, r.httpMethod());
                setNullableString(ps, 4, r.routeTemplate());
                ps.setInt(5, r.httpStatus());
                ps.setString(6, r.outcome());
                ps.setLong(7, r.jvmThreadId());
                ps.setLong(8, r.startOffsetNanos());
                ps.setLong(9, r.endOffsetNanos());
                ps.setLong(10, r.durationNanos());
                setNullableString(ps, 11, r.errorClass());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO transactions (
                  capture_id, transaction_id, request_id, manager_type, outcome, ambiguous,
                  start_offset_nanos, end_offset_nanos, duration_nanos
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (TransactionRecord t : a.transactions()) {
                ps.setString(1, captureId);
                ps.setLong(2, t.transactionId());
                setNullableLong(ps, 3, t.requestId());
                ps.setString(4, t.managerType());
                ps.setString(5, t.outcome());
                ps.setInt(6, t.ambiguous() ? 1 : 0);
                ps.setLong(7, t.startOffsetNanos());
                ps.setLong(8, t.endOffsetNanos());
                ps.setLong(9, t.durationNanos());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO physical_sessions (
                  capture_id, mysql_connection_id, slot_index, lease_count, total_lease_nanos
                ) VALUES (?, ?, ?, ?, ?)
                """)) {
            for (PhysicalSessionRecord s : a.physicalSessions()) {
                ps.setString(1, captureId);
                ps.setLong(2, s.mysqlConnectionId());
                ps.setInt(3, s.slotIndex());
                ps.setInt(4, s.leaseCount());
                ps.setLong(5, s.totalLeaseNanos());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO acquire_attempts (
                  capture_id, acquire_attempt_id, request_id, transaction_id, lease_id, pool_name,
                  outcome, error_class, sql_state, vendor_code,
                  start_offset_nanos, end_offset_nanos, wait_duration_nanos
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (AcquireAttemptRecord acq : a.acquireAttempts()) {
                ps.setString(1, captureId);
                ps.setLong(2, acq.acquireAttemptId());
                setNullableLong(ps, 3, acq.requestId());
                setNullableLong(ps, 4, acq.transactionId());
                setNullableLong(ps, 5, acq.leaseId());
                setNullableString(ps, 6, acq.poolName());
                ps.setString(7, acq.outcome());
                setNullableString(ps, 8, acq.errorClass());
                setNullableString(ps, 9, acq.sqlState());
                setNullableInt(ps, 10, acq.vendorCode());
                ps.setLong(11, acq.startOffsetNanos());
                ps.setLong(12, acq.endOffsetNanos());
                ps.setLong(13, acq.waitDurationNanos());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO connection_leases (
                  capture_id, lease_id, acquire_attempt_id, mysql_connection_id, mysql_session_status,
                  acquired_request_id, acquired_transaction_id, route_template, lease_status,
                  has_overlapping_events, osiv_extended, has_lock_wait,
                  start_offset_nanos, end_offset_nanos, duration_nanos
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (ConnectionLeaseRecord l : a.leases()) {
                ps.setString(1, captureId);
                ps.setLong(2, l.leaseId());
                ps.setLong(3, l.acquireAttemptId());
                setNullableLong(ps, 4, l.mysqlConnectionId());
                ps.setString(5, l.mysqlSessionStatus());
                setNullableLong(ps, 6, l.acquiredRequestId());
                setNullableLong(ps, 7, l.acquiredTransactionId());
                setNullableString(ps, 8, l.routeTemplate());
                ps.setString(9, l.leaseStatus());
                ps.setInt(10, l.hasOverlappingEvents() ? 1 : 0);
                ps.setInt(11, l.osivExtended() ? 1 : 0);
                ps.setInt(12, l.hasLockWait() ? 1 : 0);
                ps.setLong(13, l.startOffsetNanos());
                ps.setLong(14, l.endOffsetNanos());
                ps.setLong(15, l.durationNanos());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO sql_fingerprints (
                  capture_id, sql_fingerprint, sql_template, sql_kind, execution_count,
                  total_duration_nanos, p95_duration_nanos, max_per_lease_repeat, n_plus_one_suspicion_cnt
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (SqlHotspotRecord h : a.sqlHotspots()) {
                ps.setString(1, captureId);
                ps.setString(2, h.sqlFingerprint());
                setNullableString(ps, 3, h.sqlTemplate());
                ps.setString(4, h.sqlKind());
                ps.setLong(5, h.executionCount());
                ps.setLong(6, h.totalDurationNanos());
                ps.setLong(7, h.p95DurationNanos());
                ps.setInt(8, h.maxPerLeaseRepeat());
                ps.setInt(9, h.nPlusOneSuspectedLeases());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO jdbc_operations (
                  capture_id, event_id, lease_id, request_id, transaction_id,
                  sql_fingerprint, sql_template, sql_kind, category, jdbc_method, rollback_scope,
                  outcome, error_class, sql_state, vendor_code,
                  start_offset_nanos, end_offset_nanos, duration_nanos
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (JdbcOperationRecord o : a.jdbcOperations()) {
                addOpBatch(ps, captureId, o.eventId(), o.leaseId(), o.requestId(), o.transactionId(),
                        o.sqlFingerprint(), o.sqlTemplate(), o.sqlKind(), o.category(), o.jdbcMethod(),
                        o.rollbackScope(), o.outcome(), o.errorClass(), o.sqlState(), o.vendorCode(),
                        o.startOffsetNanos(), o.endOffsetNanos(), o.durationNanos());
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO lease_time_slices (
                  capture_id, lease_id, slice_order, attribution, source_event_id,
                  start_offset_nanos, end_offset_nanos, duration_nanos
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (LeaseTimeSliceRecord s : a.timeSlices()) {
                ps.setString(1, captureId);
                ps.setLong(2, s.leaseId());
                ps.setInt(3, s.sliceOrder());
                ps.setString(4, s.attribution().name());
                setNullableLong(ps, 5, s.sourceEventId());
                ps.setLong(6, s.startOffsetNanos());
                ps.setLong(7, s.endOffsetNanos());
                ps.setLong(8, s.durationNanos());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO lock_poll_samples (
                  capture_id, poll_id, start_offset_nanos, end_offset_nanos, duration_nanos,
                  wait_row_count, poll_gap_before, outcome
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (LockPollSampleRecord p : a.lockPollSamples()) {
                ps.setString(1, captureId);
                ps.setLong(2, p.pollId());
                ps.setLong(3, p.startOffsetNanos());
                ps.setLong(4, p.endOffsetNanos());
                ps.setLong(5, p.durationNanos());
                ps.setInt(6, p.waitRowCount());
                ps.setInt(7, p.pollGapBefore() ? 1 : 0);
                ps.setString(8, p.outcome());
                ps.addBatch();
            }
            ps.executeBatch();
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO lock_wait_edges (
                  capture_id, edge_id, poll_id, waiter_conn_id, blocker_conn_id,
                  waiter_thread_id, blocker_thread_id, waiter_trx_id, blocker_trx_id,
                  waiter_lease_id, blocker_lease_id, waiter_mapping_status, blocker_mapping_status,
                  lock_schema, lock_table, lock_index, lock_type, lock_mode, lock_status
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (LockWaitEdgeRecord w : a.lockWaitEdges()) {
                ps.setString(1, captureId);
                ps.setLong(2, w.edgeId());
                ps.setLong(3, w.pollId());
                ps.setLong(4, w.waiterConnId());
                ps.setLong(5, w.blockerConnId());
                setNullableLong(ps, 6, w.waiterThreadId());
                setNullableLong(ps, 7, w.blockerThreadId());
                setNullableString(ps, 8, w.waiterTrxId());
                setNullableString(ps, 9, w.blockerTrxId());
                setNullableLong(ps, 10, w.waiterLeaseId());
                setNullableLong(ps, 11, w.blockerLeaseId());
                ps.setString(12, w.waiterMappingStatus());
                ps.setString(13, w.blockerMappingStatus());
                setNullableString(ps, 14, w.lockSchema());
                setNullableString(ps, 15, w.lockTable());
                setNullableString(ps, 16, w.lockIndex());
                setNullableString(ps, 17, w.lockType());
                setNullableString(ps, 18, w.lockMode());
                setNullableString(ps, 19, w.lockStatus());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    @Override
    public Optional<IngestCheckpoint> findCheckpoint(String captureId) {
        return withReader(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT capture_id, byte_offset, last_event_id, updated_at FROM ingest_checkpoints WHERE capture_id = ?")) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    return Optional.of(new IngestCheckpoint(
                            rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getString(4)));
                }
            }
        });
    }

    @Override
    public List<CaptureSummaryView> listCaptures(String labelFilter, String tagFilter) {
        return withReader(conn -> {
            List<CaptureSummaryView> results = new ArrayList<>();
            String sql = """
                    SELECT capture_id, label, tags_json, schema_version, utc_anchor, duration_nanos,
                           status, completeness, observed_events, written_events, dropped_events,
                           open_leases, sql_fingerprint_mode, pool_name, max_pool_size,
                           events_path, created_at, updated_at
                    FROM capture_runs
                    ORDER BY created_at DESC, capture_id DESC
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    CaptureSummaryView view = readSummary(rs);
                    if (labelFilter != null && !labelFilter.isBlank()
                            && !view.label().toLowerCase().contains(labelFilter.toLowerCase())) {
                        continue;
                    }
                    if (tagFilter != null && !tagFilter.isBlank() && !view.tags().contains(tagFilter)) {
                        continue;
                    }
                    results.add(view);
                }
            }
            return results;
        });
    }

    @Override
    public Optional<CaptureSummaryView> findCapture(String captureId) {
        return withReader(conn -> {
            String sql = """
                    SELECT capture_id, label, tags_json, schema_version, utc_anchor, duration_nanos,
                           status, completeness, observed_events, written_events, dropped_events,
                           open_leases, sql_fingerprint_mode, pool_name, max_pool_size,
                           events_path, created_at, updated_at
                    FROM capture_runs WHERE capture_id = ?
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readSummary(rs)) : Optional.empty();
                }
            }
        });
    }

    @Override
    public boolean updateCaptureMetadata(String captureId, String label, List<String> tags) {
        return withWriterTxReturn(conn -> {
            String sql = "UPDATE capture_runs SET label = COALESCE(?, label), tags_json = COALESCE(?, tags_json), updated_at = ? WHERE capture_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                setNullableString(ps, 1, label);
                setNullableString(ps, 2, tags == null ? null : JSON.writeValueAsString(tags));
                ps.setString(3, Instant.now().toString());
                ps.setString(4, captureId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    @Override
    public boolean deleteCapture(String captureId) {
        return withWriterTxReturn(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM capture_runs WHERE capture_id = ?")) {
                ps.setString(1, captureId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    @Override
    public Optional<CaptureOverview> findOverview(String captureId) {
        return withReader(conn -> buildOverview(conn, captureId));
    }

    private static Optional<CaptureOverview> buildOverview(Connection conn, String captureId) throws SQLException {
        CaptureSummaryView run;
        boolean writerFailed;
        boolean drainTimedOut;
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT capture_id, label, tags_json, schema_version, utc_anchor, duration_nanos,
                       status, completeness, observed_events, written_events, dropped_events,
                       open_leases, sql_fingerprint_mode, pool_name, max_pool_size,
                       events_path, created_at, updated_at, writer_failed, drain_timed_out
                FROM capture_runs WHERE capture_id = ?
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                run = readSummary(rs);
                writerFailed = rs.getInt("writer_failed") != 0;
                drainTimedOut = rs.getInt("drain_timed_out") != 0;
            }
        }

        List<String> warnings = new ArrayList<>();
        if (run.droppedEvents() > 0) {
            warnings.add("EVENTS_DROPPED:" + run.droppedEvents());
        }
        if (run.openLeases() > 0) {
            warnings.add("OPEN_LEASES_AT_END:" + run.openLeases());
        }
        if (writerFailed) {
            warnings.add("WRITER_FAILED");
        }
        if (drainTimedOut) {
            warnings.add("DRAIN_TIMED_OUT");
        }

        long totalRequests = scalarLong(conn, "SELECT COUNT(*) FROM http_requests WHERE capture_id = ?", captureId);
        long totalAcquires = scalarLong(conn, "SELECT COUNT(*) FROM acquire_attempts WHERE capture_id = ?", captureId);
        long failedAcquires = scalarLong(conn, "SELECT COUNT(*) FROM acquire_attempts WHERE capture_id = ? AND outcome = 'FAILURE'", captureId);
        long lockObservations = scalarLong(conn, "SELECT COUNT(*) FROM lock_wait_edges WHERE capture_id = ?", captureId);
        int observedSessions = (int) scalarLong(conn, "SELECT COUNT(*) FROM physical_sessions WHERE capture_id = ?", captureId);
        long osivLeases = scalarLong(conn, "SELECT COUNT(*) FROM connection_leases WHERE capture_id = ? AND osiv_extended = 1", captureId);
        long openLeases = scalarLong(conn, "SELECT COUNT(*) FROM connection_leases WHERE capture_id = ? AND lease_status != 'CLOSED'", captureId);
        long nPlusOneLeases = scalarLong(conn, """
                SELECT COUNT(DISTINCT lease_id) FROM (
                  SELECT lease_id, sql_fingerprint, COUNT(*) AS c
                  FROM jdbc_operations
                  WHERE capture_id = ? AND category = 'JDBC_EXECUTE' AND sql_fingerprint IS NOT NULL
                  GROUP BY lease_id, sql_fingerprint
                  HAVING c >= 5
                )
                """, captureId);

        List<Double> acquireWaitsMs = new ArrayList<>();
        Map<Long, Long> acquireWaitByLease = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT lease_id, wait_duration_nanos FROM acquire_attempts WHERE capture_id = ?")) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long w = rs.getLong(2);
                    acquireWaitsMs.add(w / NANOS_PER_MS);
                    long lid = rs.getLong(1);
                    if (!rs.wasNull()) {
                        acquireWaitByLease.put(lid, w);
                    }
                }
            }
        }

        List<Double> leaseDurationsMs = new ArrayList<>();
        List<long[]> activePoints = new ArrayList<>();
        Map<String, List<Double>> routeLeaseMs = new LinkedHashMap<>();
        Map<String, List<Double>> routeAcquireMs = new LinkedHashMap<>();
        Map<String, Long> routeLeaseCounts = new LinkedHashMap<>();
        boolean anyOverlap = false;
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT lease_id, route_template, start_offset_nanos, end_offset_nanos, duration_nanos, has_overlapping_events
                FROM connection_leases WHERE capture_id = ?
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long leaseId = rs.getLong(1);
                    String route = rs.getString(2);
                    long start = rs.getLong(3);
                    long end = rs.getLong(4);
                    long dur = rs.getLong(5);
                    if (rs.getInt(6) != 0) {
                        anyOverlap = true;
                    }
                    leaseDurationsMs.add(dur / NANOS_PER_MS);
                    activePoints.add(new long[]{start, 1});
                    activePoints.add(new long[]{end, -1});
                    if (route != null) {
                        routeLeaseMs.computeIfAbsent(route, ignored -> new ArrayList<>()).add(dur / NANOS_PER_MS);
                        routeLeaseCounts.merge(route, 1L, Long::sum);
                        Long aw = acquireWaitByLease.get(leaseId);
                        if (aw != null) {
                            routeAcquireMs.computeIfAbsent(route, ignored -> new ArrayList<>()).add(aw / NANOS_PER_MS);
                        }
                    }
                }
            }
        }
        if (anyOverlap) {
            warnings.add("OVERLAPPING_EVENTS");
        }
        activePoints.sort((a, b) -> {
            int c = Long.compare(a[0], b[0]);
            return c != 0 ? c : Long.compare(a[1], b[1]);
        });
        int active = 0;
        int peak = 0;
        for (long[] p : activePoints) {
            active += (int) p[1];
            if (active > peak) {
                peak = active;
            }
        }

        EnumMap<AttributionCategory, Long> attrTotals = new EnumMap<>(AttributionCategory.class);
        for (AttributionCategory cat : AttributionCategory.values()) {
            attrTotals.put(cat, 0L);
        }
        long grandTotal = 0L;
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT attribution, SUM(duration_nanos) FROM lease_time_slices
                WHERE capture_id = ? GROUP BY attribution
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    AttributionCategory cat = AttributionCategory.valueOf(rs.getString(1));
                    long sum = rs.getLong(2);
                    attrTotals.put(cat, sum);
                    grandTotal += sum;
                }
            }
        }
        List<AttributionBreakdown> breakdowns = new ArrayList<>();
        for (AttributionCategory cat : AttributionCategory.values()) {
            long total = attrTotals.get(cat);
            breakdowns.add(new AttributionBreakdown(cat, total, grandTotal == 0L ? 0.0 : (double) total / grandTotal));
        }

        Map<String, Long> routeReqCounts = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT http_method, route_template, COUNT(*) FROM http_requests
                WHERE capture_id = ? AND route_template IS NOT NULL
                GROUP BY http_method, route_template
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    routeReqCounts.put(rs.getString(1) + " " + rs.getString(2), rs.getLong(3));
                }
            }
        }
        Map<String, Long> routeSqlCounts = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT cl.route_template, COUNT(*)
                FROM jdbc_operations jo
                JOIN connection_leases cl ON cl.capture_id = jo.capture_id AND cl.lease_id = jo.lease_id
                WHERE jo.capture_id = ? AND jo.category = 'JDBC_EXECUTE' AND cl.route_template IS NOT NULL
                GROUP BY cl.route_template
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    routeSqlCounts.put(rs.getString(1), rs.getLong(2));
                }
            }
        }
        List<RouteSummary> routes = new ArrayList<>();
        for (Map.Entry<String, Long> entry : routeReqCounts.entrySet()) {
            String key = entry.getKey();
            long reqCount = entry.getValue();
            long leaseCnt = routeLeaseCounts.getOrDefault(key, 0L);
            long sqlCnt = routeSqlCounts.getOrDefault(key, 0L);
            String[] parts = key.split(" ", 2);
            routes.add(new RouteSummary(
                    parts[0], parts.length > 1 ? parts[1] : key, reqCount,
                    reqCount == 0 ? 0.0 : round2((double) leaseCnt / reqCount),
                    CaptureAnalyzer.percentiles(routeAcquireMs.getOrDefault(key, List.of())).p95(),
                    CaptureAnalyzer.percentiles(routeLeaseMs.getOrDefault(key, List.of())).p95(),
                    leaseCnt == 0 ? 0.0 : round2((double) sqlCnt / leaseCnt)));
        }
        routes.sort(Comparator.comparingDouble(RouteSummary::p95LeaseDurationMs).reversed());

        return Optional.of(new CaptureOverview(
                run.captureId(), run.label(), run.status(), run.completeness(), List.copyOf(warnings),
                run.poolName(), run.maxPoolSize(), peak, observedSessions,
                totalRequests, totalAcquires, failedAcquires, leaseDurationsMs.size(), openLeases,
                CaptureAnalyzer.percentiles(acquireWaitsMs),
                CaptureAnalyzer.percentiles(leaseDurationsMs),
                lockObservations, nPlusOneLeases, osivLeases,
                List.copyOf(breakdowns), List.copyOf(routes)));
    }

    @Override
    public Optional<TimelineView> findTimeline(String captureId, Long fromNanos, Long toNanos,
                                               String routeFilter, boolean onlyContended, int limit) {
        int maxLeases = Math.max(1, Math.min(10_000, limit <= 0 ? 2_000 : limit));
        return withReader(conn -> {
            long duration;
            try (PreparedStatement ps = conn.prepareStatement("SELECT duration_nanos FROM capture_runs WHERE capture_id = ?")) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    duration = rs.getLong(1);
                }
            }
            long winFrom = fromNanos == null ? 0L : fromNanos;
            long winTo = toNanos == null ? duration : toNanos;

            Map<Long, Integer> slotByConn = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT mysql_connection_id, slot_index FROM physical_sessions WHERE capture_id = ?")) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        slotByConn.put(rs.getLong(1), rs.getInt(2));
                    }
                }
            }

            Map<Long, Long> acquireStartByLease = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT lease_id, start_offset_nanos FROM acquire_attempts WHERE capture_id = ? AND lease_id IS NOT NULL")) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        acquireStartByLease.put(rs.getLong(1), rs.getLong(2));
                    }
                }
            }

            Map<Long, Long> txEndByTxId = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT transaction_id, end_offset_nanos FROM transactions WHERE capture_id = ?")) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        txEndByTxId.put(rs.getLong(1), rs.getLong(2));
                    }
                }
            }

            StringBuilder sql = new StringBuilder("""
                    SELECT lease_id, acquire_attempt_id, mysql_connection_id, route_template,
                           acquired_request_id, acquired_transaction_id, lease_status,
                           osiv_extended, has_lock_wait, start_offset_nanos, end_offset_nanos
                    FROM connection_leases
                    WHERE capture_id = ? AND end_offset_nanos >= ? AND start_offset_nanos <= ?
                    """);
            if (routeFilter != null && !routeFilter.isBlank()) {
                sql.append(" AND route_template = ?");
            }
            if (onlyContended) {
                sql.append(" AND (has_lock_wait = 1 OR osiv_extended = 1)");
            }
            sql.append(" ORDER BY start_offset_nanos ASC LIMIT ?");

            List<Long> leaseIds = new ArrayList<>();
            Map<Long, List<TimelineLeaseView>> rawByConn = new TreeMap<>();
            record RawLease(long leaseId, long acquireAttemptId, long connId, String route,
                            Long reqId, Long txId, String status, boolean osiv, boolean lock,
                            long start, long end) {}
            List<RawLease> fetched = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                int idx = 1;
                ps.setString(idx++, captureId);
                ps.setLong(idx++, winFrom);
                ps.setLong(idx++, winTo);
                if (routeFilter != null && !routeFilter.isBlank()) {
                    ps.setString(idx++, routeFilter);
                }
                ps.setInt(idx, maxLeases + 1);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long lid = rs.getLong(1);
                        long connId = rs.getLong(3);
                        boolean nullConn = rs.wasNull();
                        Long reqId = rs.getLong(5);
                        if (rs.wasNull()) {
                            reqId = null;
                        }
                        Long txId = rs.getLong(6);
                        if (rs.wasNull()) {
                            txId = null;
                        }
                        fetched.add(new RawLease(lid, rs.getLong(2), nullConn ? -1L : connId,
                                rs.getString(4), reqId, txId, rs.getString(7),
                                rs.getInt(8) != 0, rs.getInt(9) != 0, rs.getLong(10), rs.getLong(11)));
                    }
                }
            }
            boolean truncated = fetched.size() > maxLeases;
            if (truncated) {
                fetched = fetched.subList(0, maxLeases);
            }
            for (RawLease r : fetched) {
                leaseIds.add(r.leaseId());
            }

            Map<Long, List<TimelineSliceView>> slicesByLease = new HashMap<>();
            if (!leaseIds.isEmpty()) {
                String sliceSql = """
                        SELECT lease_id, attribution, start_offset_nanos, end_offset_nanos
                        FROM lease_time_slices
                        WHERE capture_id = ? AND end_offset_nanos >= ? AND start_offset_nanos <= ?
                        ORDER BY lease_id ASC, slice_order ASC
                        """;
                Set<Long> idSet = Set.copyOf(leaseIds);
                try (PreparedStatement ps = conn.prepareStatement(sliceSql)) {
                    ps.setString(1, captureId);
                    ps.setLong(2, winFrom);
                    ps.setLong(3, winTo);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            long lid = rs.getLong(1);
                            if (idSet.contains(lid)) {
                                slicesByLease.computeIfAbsent(lid, ignored -> new ArrayList<>())
                                        .add(new TimelineSliceView(
                                                AttributionCategory.valueOf(rs.getString(2)),
                                                rs.getLong(3), rs.getLong(4)));
                            }
                        }
                    }
                }
            }

            for (RawLease r : fetched) {
                long acqStart = acquireStartByLease.getOrDefault(r.leaseId(), r.start());
                Long txEnd = r.txId() == null ? null : txEndByTxId.get(r.txId());
                TimelineLeaseView view = new TimelineLeaseView(
                        r.leaseId(), r.acquireAttemptId(), acqStart, r.start(), r.end(),
                        r.route(), r.reqId(), r.txId(), txEnd, r.status(), r.osiv(), r.lock(),
                        List.copyOf(slicesByLease.getOrDefault(r.leaseId(), List.of())));
                rawByConn.computeIfAbsent(r.connId(), ignored -> new ArrayList<>()).add(view);
            }

            List<TimelineLaneView> lanes = new ArrayList<>(rawByConn.size());
            int fallbackSlot = 0;
            for (Map.Entry<Long, List<TimelineLeaseView>> entry : rawByConn.entrySet()) {
                int slot = slotByConn.getOrDefault(entry.getKey(), fallbackSlot++);
                lanes.add(new TimelineLaneView(slot, entry.getKey(), List.copyOf(entry.getValue())));
            }
            lanes.sort(Comparator.comparingInt(TimelineLaneView::slotIndex));

            List<FailedAcquireView> failed = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT a.acquire_attempt_id, a.request_id, r.http_method, r.route_template,
                           a.start_offset_nanos, a.end_offset_nanos, a.error_class
                    FROM acquire_attempts a
                    LEFT JOIN http_requests r ON r.capture_id = a.capture_id AND r.request_id = a.request_id
                    WHERE a.capture_id = ? AND a.outcome = 'FAILURE'
                      AND a.end_offset_nanos >= ? AND a.start_offset_nanos <= ?
                    ORDER BY a.start_offset_nanos ASC
                    """)) {
                ps.setString(1, captureId);
                ps.setLong(2, winFrom);
                ps.setLong(3, winTo);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Long reqId = rs.getLong(2);
                        if (rs.wasNull()) {
                            reqId = null;
                        }
                        String route = rs.getString(4) == null ? null : rs.getString(3) + " " + rs.getString(4);
                        failed.add(new FailedAcquireView(rs.getLong(1), reqId, route,
                                rs.getLong(5), rs.getLong(6), rs.getString(7)));
                    }
                }
            }

            List<PollGapView> pollGaps = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT start_offset_nanos, end_offset_nanos, poll_gap_before
                    FROM lock_poll_samples WHERE capture_id = ? ORDER BY start_offset_nanos ASC
                    """)) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    long prevEnd = -1L;
                    while (rs.next()) {
                        long s = rs.getLong(1);
                        long e = rs.getLong(2);
                        if (rs.getInt(3) != 0 && prevEnd >= 0L && s > prevEnd) {
                            pollGaps.add(new PollGapView(prevEnd, s));
                        }
                        prevEnd = e;
                    }
                }
            }

            return Optional.of(new TimelineView(duration, winFrom, winTo, truncated, lanes, failed, pollGaps));
        });
    }

    @Override
    public Optional<LeaseDetailView> findLeaseDetail(String captureId, long leaseId) {
        return withReader(conn -> {
            String leaseSql = """
                    SELECT cl.lease_id, cl.acquire_attempt_id, cl.mysql_connection_id, cl.mysql_session_status,
                           cl.acquired_request_id, cl.acquired_transaction_id, cl.route_template, cl.lease_status,
                           cl.has_overlapping_events, cl.osiv_extended, cl.has_lock_wait,
                           cl.start_offset_nanos, cl.end_offset_nanos, cl.duration_nanos,
                           COALESCE(a.wait_duration_nanos, 0)
                    FROM connection_leases cl
                    LEFT JOIN acquire_attempts a ON a.capture_id = cl.capture_id AND a.acquire_attempt_id = cl.acquire_attempt_id
                    WHERE cl.capture_id = ? AND cl.lease_id = ?
                    """;
            try (PreparedStatement ps = conn.prepareStatement(leaseSql)) {
                ps.setString(1, captureId);
                ps.setLong(2, leaseId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    Long connId = rs.getLong(3);
                    if (rs.wasNull()) {
                        connId = null;
                    }
                    Long acqReqId = rs.getLong(5);
                    if (rs.wasNull()) {
                        acqReqId = null;
                    }
                    Long acqTxId = rs.getLong(6);
                    if (rs.wasNull()) {
                        acqTxId = null;
                    }
                    List<LeaseTimeSliceRecord> slices = new ArrayList<>();
                    try (PreparedStatement sps = conn.prepareStatement("""
                            SELECT lease_id, slice_order, attribution, source_event_id,
                                   start_offset_nanos, end_offset_nanos, duration_nanos
                            FROM lease_time_slices WHERE capture_id = ? AND lease_id = ? ORDER BY slice_order ASC
                            """)) {
                        sps.setString(1, captureId);
                        sps.setLong(2, leaseId);
                        try (ResultSet srs = sps.executeQuery()) {
                            while (srs.next()) {
                                Long srcId = srs.getLong(4);
                                if (srs.wasNull()) {
                                    srcId = null;
                                }
                                slices.add(new LeaseTimeSliceRecord(srs.getLong(1), srs.getInt(2),
                                        AttributionCategory.valueOf(srs.getString(3)), srcId,
                                        srs.getLong(5), srs.getLong(6), srs.getLong(7)));
                            }
                        }
                    }
                    List<JdbcOperationRecord> ops = new ArrayList<>();
                    try (PreparedStatement opsPs = conn.prepareStatement("""
                            SELECT event_id, lease_id, request_id, transaction_id, sql_fingerprint, sql_template,
                                   sql_kind, category, jdbc_method, rollback_scope, outcome, error_class,
                                   sql_state, vendor_code, start_offset_nanos, end_offset_nanos, duration_nanos
                            FROM jdbc_operations WHERE capture_id = ? AND lease_id = ? ORDER BY start_offset_nanos ASC
                            """)) {
                        opsPs.setString(1, captureId);
                        opsPs.setLong(2, leaseId);
                        try (ResultSet ors = opsPs.executeQuery()) {
                            while (ors.next()) {
                                Long reqId = ors.getLong(3);
                                if (ors.wasNull()) {
                                    reqId = null;
                                }
                                Long txId = ors.getLong(4);
                                if (ors.wasNull()) {
                                    txId = null;
                                }
                                Integer vendor = ors.getInt(14);
                                if (ors.wasNull()) {
                                    vendor = null;
                                }
                                ops.add(new JdbcOperationRecord(ors.getLong(1), ors.getLong(2), reqId, txId,
                                        ors.getString(5), ors.getString(6), ors.getString(7), ors.getString(8),
                                        ors.getString(9), ors.getString(10), ors.getString(11), ors.getString(12),
                                        ors.getString(13), vendor, ors.getLong(15), ors.getLong(16), ors.getLong(17)));
                            }
                        }
                    }
                    List<LockWaitEdgeRecord> edges = new ArrayList<>();
                    try (PreparedStatement eps = conn.prepareStatement("""
                            SELECT edge_id, poll_id, waiter_conn_id, blocker_conn_id, waiter_thread_id, blocker_thread_id,
                                   waiter_trx_id, blocker_trx_id, waiter_lease_id, blocker_lease_id,
                                   waiter_mapping_status, blocker_mapping_status,
                                   lock_schema, lock_table, lock_index, lock_type, lock_mode, lock_status
                            FROM lock_wait_edges
                            WHERE capture_id = ? AND (waiter_lease_id = ? OR blocker_lease_id = ?)
                            ORDER BY poll_id ASC, edge_id ASC
                            """)) {
                        eps.setString(1, captureId);
                        eps.setLong(2, leaseId);
                        eps.setLong(3, leaseId);
                        try (ResultSet ers = eps.executeQuery()) {
                            while (ers.next()) {
                                edges.add(readLockEdge(ers));
                            }
                        }
                    }
                    TransactionSummary txSummary = null;
                    if (acqTxId != null) {
                        try (PreparedStatement tps = conn.prepareStatement("""
                                SELECT transaction_id, manager_type, outcome, ambiguous,
                                       start_offset_nanos, end_offset_nanos, duration_nanos
                                FROM transactions WHERE capture_id = ? AND transaction_id = ?
                                """)) {
                            tps.setString(1, captureId);
                            tps.setLong(2, acqTxId);
                            try (ResultSet trs = tps.executeQuery()) {
                                if (trs.next()) {
                                    txSummary = new TransactionSummary(
                                            trs.getLong(1), trs.getString(2), trs.getString(3),
                                            trs.getInt(4) != 0, trs.getLong(5), trs.getLong(6), trs.getLong(7));
                                }
                            }
                        }
                    }
                    return Optional.of(new LeaseDetailView(
                            rs.getLong(1), rs.getLong(2), connId, rs.getString(4),
                            acqReqId, acqTxId, txSummary, rs.getString(7), rs.getString(8),
                            rs.getInt(9) != 0, rs.getInt(10) != 0, rs.getInt(11) != 0,
                            rs.getLong(15), rs.getLong(12), rs.getLong(13), rs.getLong(14),
                            slices, ops, edges));
                }
            }
        });
    }

    @Override
    public List<SqlHotspotView> findSqlHotspots(String captureId, String sortBy, int nPlusOneThreshold) {
        int threshold = Math.max(2, nPlusOneThreshold <= 0 ? 5 : nPlusOneThreshold);
        return withReader(conn -> {
            List<SqlHotspotRecord> raw = loadSqlHotspots(conn, captureId, threshold);
            List<SqlHotspotView> views = new ArrayList<>(raw.size());
            for (SqlHotspotRecord r : raw) {
                views.add(new SqlHotspotView(
                        r.sqlFingerprint(), r.sqlKind(), r.sqlTemplate(), r.executionCount(),
                        round2(r.totalDurationNanos() / NANOS_PER_MS),
                        round2(r.avgDurationNanos() / NANOS_PER_MS),
                        round2(r.p95DurationNanos() / NANOS_PER_MS),
                        r.maxPerLeaseRepeat(), r.nPlusOneSuspectedLeases(),
                        r.affectedRoutes(), r.sampleLeaseIds()));
            }
            Comparator<SqlHotspotView> cmp = switch (sortBy == null ? "totalTime" : sortBy) {
                case "count" -> Comparator.comparingLong(SqlHotspotView::executionCount).reversed();
                case "p95" -> Comparator.comparingDouble(SqlHotspotView::p95DurationMs).reversed();
                case "nPlusOne" -> Comparator.comparingInt(SqlHotspotView::nPlusOneSuspectedLeases).reversed();
                default -> Comparator.comparingDouble(SqlHotspotView::totalDurationMs).reversed();
            };
            views.sort(cmp);
            return views;
        });
    }

    private static List<SqlHotspotRecord> loadSqlHotspots(Connection conn, String captureId, int threshold) throws SQLException {
        Map<String, SqlHotspotRecord> base = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT sql_fingerprint, sql_template, sql_kind, execution_count, total_duration_nanos,
                       p95_duration_nanos, max_per_lease_repeat, n_plus_one_suspicion_cnt
                FROM sql_fingerprints WHERE capture_id = ? ORDER BY total_duration_nanos DESC
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long count = rs.getLong(4);
                    long total = rs.getLong(5);
                    base.put(rs.getString(1), new SqlHotspotRecord(
                            rs.getString(1), rs.getString(2), rs.getString(3),
                            count, total, count == 0 ? 0.0 : (double) total / count,
                            rs.getLong(6), rs.getInt(7), rs.getInt(8),
                            List.of(), List.of()));
                }
            }
        }
        if (base.isEmpty()) {
            return List.of();
        }
        Map<String, Set<String>> routesByFp = new HashMap<>();
        Map<String, Map<Long, Integer>> repeatByFp = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT jo.sql_fingerprint, jo.lease_id, cl.route_template, COUNT(*)
                FROM jdbc_operations jo
                LEFT JOIN connection_leases cl ON cl.capture_id = jo.capture_id AND cl.lease_id = jo.lease_id
                WHERE jo.capture_id = ? AND jo.category = 'JDBC_EXECUTE' AND jo.sql_fingerprint IS NOT NULL
                GROUP BY jo.sql_fingerprint, jo.lease_id, cl.route_template
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String fp = rs.getString(1);
                    long leaseId = rs.getLong(2);
                    String route = rs.getString(3);
                    int cnt = rs.getInt(4);
                    if (route != null) {
                        routesByFp.computeIfAbsent(fp, ignored -> new LinkedHashSet<>()).add(route);
                    }
                    repeatByFp.computeIfAbsent(fp, ignored -> new LinkedHashMap<>()).merge(leaseId, cnt, Integer::sum);
                }
            }
        }
        List<SqlHotspotRecord> enriched = new ArrayList<>(base.size());
        for (SqlHotspotRecord r : base.values()) {
            Map<Long, Integer> perLease = repeatByFp.getOrDefault(r.sqlFingerprint(), Map.of());
            int suspected = 0;
            int maxRepeat = 0;
            List<Long> samples = new ArrayList<>();
            for (Map.Entry<Long, Integer> entry : perLease.entrySet()) {
                if (entry.getValue() > maxRepeat) {
                    maxRepeat = entry.getValue();
                }
                if (entry.getValue() >= threshold) {
                    suspected++;
                    if (samples.size() < 10) {
                        samples.add(entry.getKey());
                    }
                }
            }
            if (samples.isEmpty()) {
                for (Long lid : perLease.keySet()) {
                    samples.add(lid);
                    if (samples.size() >= 10) {
                        break;
                    }
                }
            }
            enriched.add(new SqlHotspotRecord(
                    r.sqlFingerprint(), r.sqlTemplate(), r.sqlKind(), r.executionCount(),
                    r.totalDurationNanos(), r.avgDurationNanos(), r.p95DurationNanos(),
                    Math.max(maxRepeat, r.maxPerLeaseRepeat()),
                    suspected,
                    List.copyOf(routesByFp.getOrDefault(r.sqlFingerprint(), Set.of())),
                    List.copyOf(samples)));
        }
        return enriched;
    }

    @Override
    public Optional<LockContentionView> findLocks(String captureId) {
        return withReader(conn -> {
            Integer configuredIntervalMs;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT lock_poll_interval_ms FROM capture_runs WHERE capture_id = ?")) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    int val = rs.getInt(1);
                    configuredIntervalMs = rs.wasNull() ? null : val;
                }
            }
            List<LockPollSampleRecord> samples = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT poll_id, start_offset_nanos, end_offset_nanos, duration_nanos,
                           wait_row_count, poll_gap_before, outcome
                    FROM lock_poll_samples WHERE capture_id = ? ORDER BY start_offset_nanos ASC
                    """)) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        samples.add(new LockPollSampleRecord(
                                rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                                rs.getInt(5), rs.getInt(6) != 0, rs.getString(7)));
                    }
                }
            }
            List<LockWaitEdgeRecord> edges = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT edge_id, poll_id, waiter_conn_id, blocker_conn_id, waiter_thread_id, blocker_thread_id,
                           waiter_trx_id, blocker_trx_id, waiter_lease_id, blocker_lease_id,
                           waiter_mapping_status, blocker_mapping_status,
                           lock_schema, lock_table, lock_index, lock_type, lock_mode, lock_status
                    FROM lock_wait_edges WHERE capture_id = ? ORDER BY poll_id ASC, edge_id ASC
                    """)) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        edges.add(readLockEdge(rs));
                    }
                }
            }
            Map<Long, String> routeByLease = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT lease_id, route_template FROM connection_leases WHERE capture_id = ? AND route_template IS NOT NULL")) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        routeByLease.put(rs.getLong(1), rs.getString(2));
                    }
                }
            }
            return Optional.of(io.github.guseoh.scree.analyzer.LockCorrelationEngine
                    .buildView(configuredIntervalMs, samples, edges, routeByLease));
        });
    }

    @Override
    public CompareReport compare(String baseCaptureId, String targetCaptureId) {
        return withReader(conn -> {
            CaptureOverview base = buildOverview(conn, baseCaptureId)
                    .orElseThrow(() -> new NoSuchElementException("Capture not found: " + baseCaptureId));
            CaptureOverview target = buildOverview(conn, targetCaptureId)
                    .orElseThrow(() -> new NoSuchElementException("Capture not found: " + targetCaptureId));
            List<SqlHotspotRecord> baseSql = loadSqlHotspots(conn, baseCaptureId, 5);
            List<SqlHotspotRecord> targetSql = loadSqlHotspots(conn, targetCaptureId, 5);
            return CompareEngine.compare(base, baseSql, target, targetSql);
        });
    }

    @Override
    public AnalyzedCapture reindex(String captureId, Path eventsPath) throws IOException {
        Path abs = eventsPath.toAbsolutePath();
        long fileSize = Files.size(abs);
        AnalyzedCapture analyzed = CaptureAnalyzer.analyzeFile(abs);
        long lastEventId = analyzed.jdbcOperations().stream().mapToLong(JdbcOperationRecord::eventId).max().orElse(0L);
        finalizeCapture(captureId, analyzed, fileSize, lastEventId);
        return analyzed;
    }

    private static void ensureCaptureRunExists(Connection conn, String captureId, String now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT OR IGNORE INTO capture_runs (
                  capture_id, label, tags_json, schema_version, utc_anchor, status, completeness,
                  sql_fingerprint_mode, events_path, created_at, updated_at
                ) VALUES (?, 'capture', '[]', 2, '', 'CAPTURING', 'INCOMPLETE', 'NORMALIZED', '', ?, ?)
                """)) {
            ps.setString(1, captureId);
            ps.setString(2, now);
            ps.setString(3, now);
            ps.executeUpdate();
        }
    }

    private static void updateCaptureEndCounters(Connection conn, String captureId,
                                                 CaptureEndEvent end, String now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE capture_runs SET
                  duration_nanos = ?, status = 'COMPLETED', completeness = ?,
                  observed_events = ?, written_events = ?, dropped_events = ?,
                  open_leases = ?, writer_failed = ?, drain_timed_out = ?, updated_at = ?
                WHERE capture_id = ?
                """)) {
            ps.setLong(1, end.endOffsetNanos());
            ps.setString(2, end.status());
            ps.setLong(3, end.observed());
            ps.setLong(4, end.written());
            ps.setLong(5, end.dropped());
            ps.setLong(6, end.openLeases());
            ps.setInt(7, end.writerFailed() ? 1 : 0);
            ps.setInt(8, end.drainTimedOut() ? 1 : 0);
            ps.setString(9, now);
            ps.setString(10, captureId);
            ps.executeUpdate();
        }
    }

    private static void upsertCheckpoint(Connection conn, String captureId,
                                         long byteOffset, long lastEventId, String now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO ingest_checkpoints (capture_id, byte_offset, last_event_id, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(capture_id) DO UPDATE SET
                  byte_offset = MAX(ingest_checkpoints.byte_offset, excluded.byte_offset),
                  last_event_id = MAX(ingest_checkpoints.last_event_id, excluded.last_event_id),
                  updated_at = excluded.updated_at
                """)) {
            ps.setString(1, captureId);
            ps.setLong(2, byteOffset);
            ps.setLong(3, lastEventId);
            ps.setString(4, now);
            ps.executeUpdate();
        }
    }

    private static void addOpBatch(PreparedStatement ps, String captureId, long eventId, long leaseId,
                                   Long requestId, Long transactionId, String sqlFingerprint,
                                   String sqlTemplate, String sqlKind, String category, String jdbcMethod,
                                   String rollbackScope, String outcome, String errorClass,
                                   String sqlState, Integer vendorCode,
                                   long start, long end, long duration) throws SQLException {
        ps.setString(1, captureId);
        ps.setLong(2, eventId);
        ps.setLong(3, leaseId);
        setNullableLong(ps, 4, requestId);
        setNullableLong(ps, 5, transactionId);
        setNullableString(ps, 6, sqlFingerprint);
        setNullableString(ps, 7, sqlTemplate);
        setNullableString(ps, 8, sqlKind);
        ps.setString(9, category);
        ps.setString(10, jdbcMethod);
        setNullableString(ps, 11, rollbackScope);
        ps.setString(12, outcome);
        setNullableString(ps, 13, errorClass);
        setNullableString(ps, 14, sqlState);
        setNullableInt(ps, 15, vendorCode);
        ps.setLong(16, start);
        ps.setLong(17, end);
        ps.setLong(18, duration);
        ps.addBatch();
    }

    private static CaptureSummaryView readSummary(ResultSet rs) throws SQLException {
        List<String> tags = new ArrayList<>();
        String tagsJson = rs.getString("tags_json");
        if (tagsJson != null && !tagsJson.isBlank()) {
            JsonNode arr = JSON.readTree(tagsJson);
            if (arr.isArray()) {
                for (JsonNode item : arr) {
                    if (item.isString()) {
                        tags.add(item.asString());
                    }
                }
            }
        }
        int maxPool = rs.getInt("max_pool_size");
        Integer maxPoolSize = rs.wasNull() ? null : maxPool;
        return new CaptureSummaryView(
                rs.getString("capture_id"), rs.getString("label"), List.copyOf(tags),
                rs.getInt("schema_version"), rs.getString("utc_anchor"), rs.getLong("duration_nanos"),
                rs.getString("status"), rs.getString("completeness"),
                rs.getLong("observed_events"), rs.getLong("written_events"),
                rs.getLong("dropped_events"), rs.getLong("open_leases"),
                rs.getString("sql_fingerprint_mode"), rs.getString("pool_name"), maxPoolSize,
                rs.getString("events_path"), rs.getString("created_at"), rs.getString("updated_at"));
    }

    private static LockWaitEdgeRecord readLockEdge(ResultSet rs) throws SQLException {
        Long waiterThread = rs.getLong(5);
        if (rs.wasNull()) {
            waiterThread = null;
        }
        Long blockerThread = rs.getLong(6);
        if (rs.wasNull()) {
            blockerThread = null;
        }
        Long waiterLease = rs.getLong(9);
        if (rs.wasNull()) {
            waiterLease = null;
        }
        Long blockerLease = rs.getLong(10);
        if (rs.wasNull()) {
            blockerLease = null;
        }
        return new LockWaitEdgeRecord(
                rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                waiterThread, blockerThread, rs.getString(7), rs.getString(8),
                waiterLease, blockerLease, rs.getString(11), rs.getString(12),
                rs.getString(13), rs.getString(14), rs.getString(15),
                rs.getString(16), rs.getString(17), rs.getString(18));
    }

    private static long scalarLong(Connection conn, String sql, String captureId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private void withWriterTx(SqlConsumer action) {
        withWriterTxReturn(conn -> {
            action.accept(conn);
            return null;
        });
    }

    private <T> T withWriterTxReturn(SqlFunction<T> action) {
        ensureInitialized();
        synchronized (writerLock) {
            try {
                writer.setAutoCommit(false);
                try {
                    T result = action.apply(writer);
                    writer.commit();
                    return result;
                } catch (Throwable failure) {
                    try {
                        writer.rollback();
                    } catch (SQLException suppressed) {
                        failure.addSuppressed(suppressed);
                    }
                    throw failure;
                } finally {
                    writer.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new IllegalStateException("SQLite write transaction failed", e);
            }
        }
    }

    private <T> T withReader(SqlFunction<T> action) {
        ensureInitialized();
        Connection conn;
        try {
            conn = readerPool.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while acquiring SQLite reader connection", e);
        }
        try {
            return action.apply(conn);
        } catch (SQLException e) {
            throw new IllegalStateException("SQLite read query failed", e);
        } finally {
            readerPool.offer(conn);
        }
    }

    private void ensureInitialized() {
        if (!initialized) {
            throw new IllegalStateException("SqliteCaptureStore has not been initialized");
        }
    }

    private static void setNullableString(PreparedStatement ps, int idx, String value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, Types.VARCHAR);
        } else {
            ps.setString(idx, value);
        }
    }

    private static void setNullableLong(PreparedStatement ps, int idx, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, Types.BIGINT);
        } else {
            ps.setLong(idx, value);
        }
    }

    private static void setNullableInt(PreparedStatement ps, int idx, Integer value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, Types.INTEGER);
        } else {
            ps.setInt(idx, value);
        }
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    @Override
    public void close() {
        synchronized (writerLock) {
            initialized = false;
            if (readerPool != null) {
                readerPool.clear();
            }
            for (Connection reader : allReaders) {
                closeQuietly(reader);
            }
            allReaders = List.of();
            if (writer != null) {
                closeQuietly(writer);
                writer = null;
            }
        }
    }

    private static void closeQuietly(Connection conn) {
        try {
            conn.close();
        } catch (SQLException ignored) {
            // Best-effort cleanup so Windows releases SQLite WAL file locks.
        }
    }

    @FunctionalInterface
    private interface SqlConsumer {
        void accept(Connection conn) throws SQLException;
    }

    @FunctionalInterface
    private interface SqlFunction<T> {
        T apply(Connection conn) throws SQLException;
    }
}
