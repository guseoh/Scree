package io.github.guseoh.scree.server.store;

import io.github.guseoh.scree.analyzer.JdbcOperationMapper;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.AcquireAttemptRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureRunRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.ConnectionLeaseRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.HttpRequestRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LockPollSampleRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LockWaitEdgeRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.PhysicalSessionRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.SqlHotspotRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.TransactionRecord;
import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.HttpRequestEvent;
import io.github.guseoh.scree.core.event.LeaseAcquireEvent;
import io.github.guseoh.scree.core.event.LockPollSampleEvent;
import io.github.guseoh.scree.core.event.LockWaitObservedEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import static io.github.guseoh.scree.server.store.SqliteConnectionManager.setNullableInt;
import static io.github.guseoh.scree.server.store.SqliteConnectionManager.setNullableLong;
import static io.github.guseoh.scree.server.store.SqliteConnectionManager.setNullableString;

/** Handles live batch writes, idempotent finalize, and checkpoint persistence for SQLite WAL. */
final class SqliteIngestDao {
    private static final int BATCH_CHUNK_SIZE = 2_000;
    private static final JsonMapper JSON = new JsonMapper();
    private final SqliteConnectionManager cm;

    SqliteIngestDao(SqliteConnectionManager cm) {
        this.cm = cm;
    }

    void upsertCaptureStart(CaptureStartEvent event, Path eventsPath) {
        String now = Instant.now().toString();
        cm.withWriterTx(conn -> {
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
            try (var ps = conn.prepareStatement("UPDATE capture_runs SET pool_limits = ? WHERE capture_id = ?")) {
                ps.setString(1, JSON.writeValueAsString(event.poolLimits()));
                ps.setString(2, event.captureId());
                ps.executeUpdate();
            }
        });
    }

    void saveIngestBatch(String captureId, List<ScreeEvent> events, long nextByteOffset, long lastEventId) {
        String now = Instant.now().toString();
        cm.withWriterTx(conn -> {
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
                    JdbcOperationRecord op = JdbcOperationMapper.fromEvent(event);
                    if (op != null) {
                        addOpBatch(opPs, captureId, op);
                        continue;
                    }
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
                        case CaptureEndEvent end -> updateCaptureEndCounters(conn, captureId, end, now);
                        default -> {}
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

    void finalizeCapture(String captureId, AnalyzedCapture analyzed, Path eventsPath,
                         long finalByteOffset, long lastEventId) {
        String now = Instant.now().toString();
        String eventsPathStr = eventsPath == null ? null : eventsPath.toAbsolutePath().toString();
        cm.withWriterTx(conn -> {
            CaptureRunRecord run = analyzed.run();
            ensureCaptureRunExists(conn, captureId, now);
            String updateRun = """
                    UPDATE capture_runs SET
                      label = ?, tags_json = ?, schema_version = ?, utc_anchor = ?, duration_nanos = ?,
                      status = ?, completeness = ?, observed_events = ?, written_events = ?,
                      dropped_events = ?, open_leases = ?, writer_failed = ?, drain_timed_out = ?,
                      sql_fingerprint_mode = ?, lock_poll_interval_ms = ?, pool_name = ?,
                      max_pool_size = ?, mysql_server_version = ?,
                      events_path = COALESCE(NULLIF(?, ''), events_path),
                      updated_at = ?, observation_failures = ?, sql_analysis_failures = ?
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
                setNullableString(ps, 19, eventsPathStr);
                ps.setString(20, now);
                ps.setLong(21, run.observationFailures());
                ps.setLong(22, run.sqlAnalysisFailures());
                ps.setString(23, captureId);
                ps.executeUpdate();
            }

            String[] childTables = {
                    "diagnostic_sites", "lock_wait_edges", "lock_poll_samples", "lease_time_slices", "jdbc_operations",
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
        insertChunked(conn, """
                INSERT INTO http_requests (
                  capture_id, request_id, http_method, route_template, http_status, outcome,
                  jvm_thread_id, start_offset_nanos, end_offset_nanos, duration_nanos, error_class
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, a.requests(), (ps, r) -> {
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
        });

        insertChunked(conn, """
                INSERT INTO transactions (
                  capture_id, transaction_id, request_id, manager_type, outcome, ambiguous,
                  start_offset_nanos, end_offset_nanos, duration_nanos
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, a.transactions(), (ps, t) -> {
            ps.setString(1, captureId);
            ps.setLong(2, t.transactionId());
            setNullableLong(ps, 3, t.requestId());
            ps.setString(4, t.managerType());
            ps.setString(5, t.outcome());
            ps.setInt(6, t.ambiguous() ? 1 : 0);
            ps.setLong(7, t.startOffsetNanos());
            ps.setLong(8, t.endOffsetNanos());
            ps.setLong(9, t.durationNanos());
        });

        insertChunked(conn, """
                INSERT INTO physical_sessions (
                  capture_id, mysql_connection_id, slot_index, lease_count, total_lease_nanos
                ) VALUES (?, ?, ?, ?, ?)
                """, a.physicalSessions(), (ps, s) -> {
            ps.setString(1, captureId);
            ps.setLong(2, s.mysqlConnectionId());
            ps.setInt(3, s.slotIndex());
            ps.setInt(4, s.leaseCount());
            ps.setLong(5, s.totalLeaseNanos());
        });

        insertChunked(conn, """
                INSERT INTO acquire_attempts (
                  capture_id, acquire_attempt_id, request_id, transaction_id, lease_id, pool_name,
                  outcome, error_class, sql_state, vendor_code,
                  start_offset_nanos, end_offset_nanos, wait_duration_nanos
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, a.acquireAttempts(), (ps, acq) -> {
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
        });

        insertChunked(conn, """
                INSERT INTO connection_leases (
                  capture_id, lease_id, acquire_attempt_id, mysql_connection_id, mysql_session_status,
                  acquired_request_id, acquired_transaction_id, route_template, lease_status,
                  has_overlapping_events, osiv_extended, has_lock_wait,
                  start_offset_nanos, end_offset_nanos, duration_nanos, call_site, post_tx_idle_hold
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, a.leases(), (ps, l) -> {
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
            setNullableString(ps, 16, l.callSite());
            ps.setInt(17, l.postTxIdleHold() ? 1 : 0);
        });

        insertChunked(conn, """
                INSERT INTO diagnostic_sites (capture_id, kind, source_id, frame) VALUES (?, ?, ?, ?)
                """, a.sites(), (ps, site) -> {
            ps.setString(1, captureId);
            ps.setString(2, site.kind());
            ps.setLong(3, site.sourceId());
            ps.setString(4, site.frame());
        });

        insertChunked(conn, """
                INSERT INTO sql_fingerprints (
                  capture_id, sql_fingerprint, sql_template, sql_kind, execution_count,
                  total_duration_nanos, p95_duration_nanos, max_per_lease_repeat, n_plus_one_suspicion_cnt
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, a.sqlHotspots(), (ps, h) -> {
            ps.setString(1, captureId);
            ps.setString(2, h.sqlFingerprint());
            setNullableString(ps, 3, h.sqlTemplate());
            ps.setString(4, h.sqlKind());
            ps.setLong(5, h.executionCount());
            ps.setLong(6, h.totalDurationNanos());
            ps.setLong(7, h.p95DurationNanos());
            ps.setInt(8, h.maxPerLeaseRepeat());
            ps.setInt(9, h.nPlusOneSuspectedLeases());
        });

        insertChunked(conn, """
                INSERT INTO jdbc_operations (
                  capture_id, event_id, lease_id, request_id, transaction_id,
                  sql_fingerprint, sql_template, sql_kind, category, jdbc_method, rollback_scope,
                  outcome, error_class, sql_state, vendor_code,
                  start_offset_nanos, end_offset_nanos, duration_nanos
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, a.jdbcOperations(), (ps, o) -> addOpFields(ps, captureId, o));

        insertChunked(conn, """
                INSERT INTO lease_time_slices (
                  capture_id, lease_id, slice_order, attribution, source_event_id,
                  start_offset_nanos, end_offset_nanos, duration_nanos
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, a.timeSlices(), (ps, s) -> {
            ps.setString(1, captureId);
            ps.setLong(2, s.leaseId());
            ps.setInt(3, s.sliceOrder());
            ps.setString(4, s.attribution().name());
            setNullableLong(ps, 5, s.sourceEventId());
            ps.setLong(6, s.startOffsetNanos());
            ps.setLong(7, s.endOffsetNanos());
            ps.setLong(8, s.durationNanos());
        });

        insertChunked(conn, """
                INSERT INTO lock_poll_samples (
                  capture_id, poll_id, start_offset_nanos, end_offset_nanos, duration_nanos,
                  wait_row_count, poll_gap_before, outcome
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, a.lockPollSamples(), (ps, p) -> {
            ps.setString(1, captureId);
            ps.setLong(2, p.pollId());
            ps.setLong(3, p.startOffsetNanos());
            ps.setLong(4, p.endOffsetNanos());
            ps.setLong(5, p.durationNanos());
            ps.setInt(6, p.waitRowCount());
            ps.setInt(7, p.pollGapBefore() ? 1 : 0);
            ps.setString(8, p.outcome());
        });

        insertChunked(conn, """
                INSERT INTO lock_wait_edges (
                  capture_id, edge_id, poll_id, waiter_conn_id, blocker_conn_id,
                  waiter_thread_id, blocker_thread_id, waiter_trx_id, blocker_trx_id,
                  waiter_lease_id, blocker_lease_id, waiter_mapping_status, blocker_mapping_status,
                  lock_schema, lock_table, lock_index, lock_type, lock_mode, lock_status
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, a.lockWaitEdges(), (ps, w) -> {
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
        });
    }

    private static <T> void insertChunked(Connection conn, String sql, List<T> items,
                                            RowBinder<T> binder) throws SQLException {
        if (items.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int count = 0;
            for (T item : items) {
                binder.bind(ps, item);
                ps.addBatch();
                if (++count % BATCH_CHUNK_SIZE == 0) {
                    ps.executeBatch();
                }
            }
            if (count % BATCH_CHUNK_SIZE != 0) {
                ps.executeBatch();
            }
        }
    }

    private static void addOpBatch(PreparedStatement ps, String captureId, JdbcOperationRecord o) throws SQLException {
        addOpFields(ps, captureId, o);
        ps.addBatch();
    }

    private static void addOpFields(PreparedStatement ps, String captureId, JdbcOperationRecord o) throws SQLException {
        ps.setString(1, captureId);
        ps.setLong(2, o.eventId());
        ps.setLong(3, o.leaseId());
        setNullableLong(ps, 4, o.requestId());
        setNullableLong(ps, 5, o.transactionId());
        setNullableString(ps, 6, o.sqlFingerprint());
        setNullableString(ps, 7, o.sqlTemplate());
        setNullableString(ps, 8, o.sqlKind());
        ps.setString(9, o.category());
        ps.setString(10, o.jdbcMethod());
        setNullableString(ps, 11, o.rollbackScope());
        ps.setString(12, o.outcome());
        setNullableString(ps, 13, o.errorClass());
        setNullableString(ps, 14, o.sqlState());
        setNullableInt(ps, 15, o.vendorCode());
        ps.setLong(16, o.startOffsetNanos());
        ps.setLong(17, o.endOffsetNanos());
        ps.setLong(18, o.durationNanos());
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
                  open_leases = ?, writer_failed = ?, drain_timed_out = ?, updated_at = ?,
                  observation_failures = ?, sql_analysis_failures = ?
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
            ps.setLong(10, end.observationFailures());
            ps.setLong(11, end.sqlAnalysisFailures());
            ps.setString(12, captureId);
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

    @FunctionalInterface
    private interface RowBinder<T> {
        void bind(PreparedStatement ps, T item) throws SQLException;
    }
}
