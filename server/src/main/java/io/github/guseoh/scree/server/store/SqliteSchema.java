package io.github.guseoh.scree.server.store;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** SQLite WAL schema DDL and composite indexes for Scree capture storage. */
final class SqliteSchema {
    /** One external call can overlap several leases, so the lease is part of the key. */
    private static final String JDBC_OPERATIONS_DDL = """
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
              PRIMARY KEY (capture_id, event_id, lease_id)
            )
            """;

    private SqliteSchema() {}

    static void createSchemaAndIndexes(Connection conn) throws SQLException {
        addLeaseToJdbcOperationsKey(conn);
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
                  updated_at            TEXT NOT NULL,
                  observation_failures  INTEGER NOT NULL DEFAULT 0,
                  sql_analysis_failures INTEGER NOT NULL DEFAULT 0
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
                CREATE TABLE IF NOT EXISTS diagnostic_sites (
                  capture_id TEXT NOT NULL REFERENCES capture_runs(capture_id) ON DELETE CASCADE,
                  kind TEXT NOT NULL, source_id INTEGER NOT NULL, frame TEXT NOT NULL,
                  PRIMARY KEY (capture_id, kind, source_id)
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
                  call_site               TEXT,
                  post_tx_idle_hold       INTEGER NOT NULL DEFAULT 0,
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
                JDBC_OPERATIONS_DDL,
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
                "CREATE INDEX IF NOT EXISTS idx_slices_capture_time ON lease_time_slices (capture_id, start_offset_nanos, end_offset_nanos)",
                "CREATE INDEX IF NOT EXISTS idx_lock_edges_poll ON lock_wait_edges (capture_id, poll_id)",
                "CREATE INDEX IF NOT EXISTS idx_lock_edges_waiter ON lock_wait_edges (capture_id, waiter_lease_id)",
                "CREATE INDEX IF NOT EXISTS idx_lock_edges_blocker ON lock_wait_edges (capture_id, blocker_lease_id)"
        };
        try (Statement stmt = conn.createStatement()) {
            for (String sql : ddl) {
                stmt.execute(sql);
            }
        }
        ensureColumnExists(conn, "capture_runs", "pool_limits", "TEXT");
        ensureColumnExists(conn, "capture_runs", "observation_failures", "INTEGER NOT NULL DEFAULT 0");
        ensureColumnExists(conn, "capture_runs", "sql_analysis_failures", "INTEGER NOT NULL DEFAULT 0");
        ensureColumnExists(conn, "connection_leases", "call_site", "TEXT");
        ensureColumnExists(conn, "connection_leases", "post_tx_idle_hold", "INTEGER NOT NULL DEFAULT 0");
    }

    /** Rebuilds a table created before the lease joined its key, keeping every row. Runs before the indexes exist again. */
    private static void addLeaseToJdbcOperationsKey(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("""
                    SELECT COUNT(*), COALESCE(SUM(name = 'lease_id' AND pk > 0), 0)
                    FROM pragma_table_info('jdbc_operations')
                    """)) {
                rs.next();
                if (rs.getInt(1) == 0 || rs.getInt(2) > 0) {
                    return;
                }
            }
            boolean autoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                stmt.execute("ALTER TABLE jdbc_operations RENAME TO jdbc_operations_old_key");
                stmt.execute(JDBC_OPERATIONS_DDL);
                stmt.execute("""
                        INSERT INTO jdbc_operations
                        SELECT capture_id, event_id, lease_id, request_id, transaction_id, sql_fingerprint, sql_template,
                               sql_kind, category, jdbc_method, rollback_scope, outcome, error_class, sql_state,
                               vendor_code, start_offset_nanos, end_offset_nanos, duration_nanos
                        FROM jdbc_operations_old_key
                        """);
                stmt.execute("DROP TABLE jdbc_operations_old_key");
                conn.commit();
            } catch (SQLException | RuntimeException failure) {
                conn.rollback();
                throw failure;
            } finally {
                conn.setAutoCommit(autoCommit);
            }
        }
    }

    static void ensureColumnExists(Connection conn, String table, String column, String columnDef) throws SQLException {
        boolean found = false;
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    found = true;
                    break;
                }
            }
        }
        if (!found) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + columnDef);
            }
        }
    }
}
