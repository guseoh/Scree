package io.github.guseoh.scree.server.store;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.CompareEngine;
import io.github.guseoh.scree.analyzer.ConnectionUsageAnalyzer;
import io.github.guseoh.scree.analyzer.LockCorrelationEngine;
import io.github.guseoh.scree.analyzer.LockCorrelationEngine.LockContentionView;
import io.github.guseoh.scree.analyzer.PerfettoExporter;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.AttributionBreakdown;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureOverview;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.ConnectionLeaseRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LockPollSampleRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LockWaitEdgeRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.RouteSummary;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.SqlHotspotRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;
import io.github.guseoh.scree.analyzer.model.CompareReport;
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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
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
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static io.github.guseoh.scree.server.store.SqliteConnectionManager.readNullableInt;
import static io.github.guseoh.scree.server.store.SqliteConnectionManager.readNullableLong;
import static io.github.guseoh.scree.server.store.SqliteConnectionManager.setNullableString;

/** Handles all SQLite read queries, metadata CRUD, overview/timeline/lock/SQL aggregations, and compare. */
final class SqliteQueryDao {
    private static final double NANOS_PER_MS = 1_000_000.0;
    private static final JsonMapper JSON = new JsonMapper();
    private final SqliteConnectionManager cm;

    SqliteQueryDao(SqliteConnectionManager cm) {
        this.cm = cm;
    }

    Optional<IngestCheckpoint> findCheckpoint(String captureId) {
        return cm.withReader(conn -> {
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

    List<CaptureSummaryView> listCaptures(String labelFilter, String tagFilter) {
        return cm.withReader(conn -> {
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

    Optional<CaptureSummaryView> findCapture(String captureId) {
        return cm.withReader(conn -> {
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

    boolean updateCaptureMetadata(String captureId, String label, List<String> tags) {
        return cm.withWriterTxReturn(conn -> {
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

    boolean deleteCapture(String captureId) {
        return cm.withWriterTxReturn(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM capture_runs WHERE capture_id = ?")) {
                ps.setString(1, captureId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    Optional<CaptureOverview> findOverview(String captureId) {
        return cm.withReader(conn -> buildOverview(conn, captureId));
    }

    private static Optional<CaptureOverview> buildOverview(Connection conn, String captureId) throws SQLException {
        CaptureSummaryView run;
        boolean writerFailed;
        boolean drainTimedOut;
        long observationFailures;
        long sqlAnalysisFailures;
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT capture_id, label, tags_json, schema_version, utc_anchor, duration_nanos,
                       status, completeness, observed_events, written_events, dropped_events,
                       open_leases, sql_fingerprint_mode, pool_name, max_pool_size,
                       events_path, created_at, updated_at, writer_failed, drain_timed_out,
                       observation_failures, sql_analysis_failures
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
                observationFailures = rs.getLong("observation_failures");
                sqlAnalysisFailures = rs.getLong("sql_analysis_failures");
            }
        }

        List<String> warnings = new ArrayList<>();
        if (!"COMPLETED".equals(run.status())) {
            warnings.add("MISSING_CAPTURE_END");
        }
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
        if (observationFailures > 0) {
            warnings.add("OBSERVATION_FAILED:" + observationFailures);
        }
        if (sqlAnalysisFailures > 0) {
            warnings.add("SQL_ANALYSIS_FAILED:" + sqlAnalysisFailures);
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
                  WHERE capture_id = ? AND category = 'JDBC_EXECUTE' AND sql_kind = 'SELECT' AND sql_fingerprint IS NOT NULL
                  GROUP BY lease_id, sql_fingerprint
                  HAVING c >= ?
                )
                """, captureId, CaptureAnalyzer.DEFAULT_N_PLUS_ONE_THRESHOLD);

        // A request may borrow many short leases, so repeats are also counted across all leases of one request.
        long nPlusOneRequests = scalarLong(conn, """
                SELECT COUNT(DISTINCT req_id) FROM (
                  SELECT COALESCE(jo.request_id, cl.acquired_request_id) AS req_id, jo.sql_fingerprint, COUNT(*) AS c
                  FROM jdbc_operations jo
                  LEFT JOIN connection_leases cl ON cl.capture_id = jo.capture_id AND cl.lease_id = jo.lease_id
                  WHERE jo.capture_id = ? AND jo.category = 'JDBC_EXECUTE' AND jo.sql_kind = 'SELECT' AND jo.sql_fingerprint IS NOT NULL
                  GROUP BY req_id, jo.sql_fingerprint
                  HAVING req_id IS NOT NULL AND c >= ?
                )
                """, captureId, CaptureAnalyzer.DEFAULT_N_PLUS_ONE_THRESHOLD);
        long postTxIdleLeases = scalarLong(conn, "SELECT COUNT(*) FROM connection_leases WHERE capture_id = ? AND post_tx_idle_hold = 1", captureId);

        List<Double> acquireWaitsMs = new ArrayList<>();
        Map<String, List<Double>> routeAcquireMs = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                """
                SELECT r.http_method || ' ' || r.route_template, a.wait_duration_nanos
                FROM acquire_attempts a LEFT JOIN http_requests r
                  ON r.capture_id = a.capture_id AND r.request_id = a.request_id
                WHERE a.capture_id = ?
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long w = rs.getLong(2);
                    acquireWaitsMs.add(w / NANOS_PER_MS);
                    String route = rs.getString(1);
                    if (route != null) {
                        routeAcquireMs.computeIfAbsent(route, ignored -> new ArrayList<>()).add(w / NANOS_PER_MS);
                    }
                }
            }
        }

        List<Double> leaseDurationsMs = new ArrayList<>();
        List<long[]> intervals = new ArrayList<>();
        Map<String, List<Double>> routeLeaseMs = new LinkedHashMap<>();
        Map<String, Long> routeLeaseCounts = new LinkedHashMap<>();
        boolean anyOverlap = false;
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT lease_id, route_template, start_offset_nanos, end_offset_nanos, duration_nanos, has_overlapping_events
                FROM connection_leases WHERE capture_id = ?
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String route = rs.getString(2);
                    long start = rs.getLong(3);
                    long end = rs.getLong(4);
                    long dur = rs.getLong(5);
                    if (rs.getInt(6) != 0) {
                        anyOverlap = true;
                    }
                    leaseDurationsMs.add(dur / NANOS_PER_MS);
                    intervals.add(new long[]{start, end});
                    if (route != null) {
                        routeLeaseMs.computeIfAbsent(route, ignored -> new ArrayList<>()).add(dur / NANOS_PER_MS);
                        routeLeaseCounts.merge(route, 1L, Long::sum);
                    }
                }
            }
        }
        if (anyOverlap) {
            warnings.add("OVERLAPPING_EVENTS");
        }
        int peak = CaptureAnalyzer.computePeakActiveLeases(intervals);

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
        // Include lease routes that may not have a corresponding http_requests row.
        for (String route : routeLeaseCounts.keySet()) {
            routeReqCounts.putIfAbsent(route, 0L);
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
                    parts.length > 1 ? parts[0] : "OTHER",
                    parts.length > 1 ? parts[1] : key,
                    reqCount,
                    reqCount == 0 ? 0.0 : round2((double) leaseCnt / reqCount),
                    CaptureAnalyzer.percentiles(routeAcquireMs.getOrDefault(key, List.of())).p95(),
                    CaptureAnalyzer.percentiles(routeLeaseMs.getOrDefault(key, List.of())).p95(),
                    leaseCnt == 0 ? 0.0 : round2((double) sqlCnt / leaseCnt),
                    reqCount == 0 ? 0.0 : round2((double) sqlCnt / reqCount)));
        }
        routes.sort(Comparator.comparingDouble(RouteSummary::p95LeaseDurationMs).reversed());

        ConnectionUsageAnalyzer.Result usage = findConnectionUsage(conn, captureId);

        return Optional.of(new CaptureOverview(
                run.captureId(), run.label(), run.status(), run.completeness(), List.copyOf(warnings),
                run.poolName(), run.maxPoolSize(), peak, observedSessions,
                totalRequests, totalAcquires, failedAcquires, leaseDurationsMs.size(), openLeases,
                CaptureAnalyzer.percentiles(acquireWaitsMs),
                CaptureAnalyzer.percentiles(leaseDurationsMs),
                lockObservations, nPlusOneLeases, osivLeases,
                List.copyOf(breakdowns), List.copyOf(routes),
                nPlusOneRequests, postTxIdleLeases,
                usage.repeatedAcquireRequests(), usage.concurrentLeaseRequests(), usage.externalIoInTxCalls(),
                usage.warnings()));
    }

    private static ConnectionUsageAnalyzer.Result findConnectionUsage(Connection conn, String captureId)
            throws SQLException {
        List<ConnectionUsageAnalyzer.LeaseUse> leases = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT cl.lease_id, cl.acquired_request_id, cl.route_template, a.pool_name,
                       cl.start_offset_nanos, cl.end_offset_nanos
                FROM connection_leases cl
                LEFT JOIN acquire_attempts a ON a.capture_id = cl.capture_id AND a.acquire_attempt_id = cl.acquire_attempt_id
                WHERE cl.capture_id = ? AND cl.acquired_request_id IS NOT NULL
                ORDER BY cl.start_offset_nanos
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    leases.add(new ConnectionUsageAnalyzer.LeaseUse(rs.getLong(1), readNullableLong(rs, 2),
                            rs.getString(3), rs.getString(4), rs.getLong(5), rs.getLong(6)));
                }
            }
        }
        List<ConnectionUsageAnalyzer.ExternalCall> calls = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT jo.event_id, jo.lease_id, jo.request_id, jo.transaction_id, cl.route_template,
                       jo.sql_template, jo.duration_nanos
                FROM jdbc_operations jo
                LEFT JOIN connection_leases cl ON cl.capture_id = jo.capture_id AND cl.lease_id = jo.lease_id
                WHERE jo.capture_id = ? AND jo.category = 'EXTERNAL_IO'
                ORDER BY jo.event_id, jo.lease_id
                """)) {
            ps.setString(1, captureId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    calls.add(new ConnectionUsageAnalyzer.ExternalCall(rs.getLong(1), rs.getLong(2),
                            readNullableLong(rs, 3), readNullableLong(rs, 4), rs.getString(5), rs.getString(6),
                            rs.getLong(7)));
                }
            }
        }
        return ConnectionUsageAnalyzer.analyze(leases, calls);
    }

    Optional<TimelineView> findTimeline(String captureId, Long fromNanos, Long toNanos,
                                        String routeFilter, String poolFilter, boolean onlyContended, int limit) {
        int maxLeases = Math.max(1, Math.min(10_000, limit <= 0 ? 2_000 : limit));
        return cm.withReader(conn -> {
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

            List<String> availablePools = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT DISTINCT pool_name FROM acquire_attempts
                    WHERE capture_id = ? AND pool_name IS NOT NULL AND pool_name != ''
                    ORDER BY pool_name ASC
                    """)) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        availablePools.add(rs.getString(1));
                    }
                }
            }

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

            StringBuilder sql = new StringBuilder("""
                    SELECT cl.lease_id, cl.acquire_attempt_id, cl.mysql_connection_id, cl.route_template,
                           cl.acquired_request_id, cl.acquired_transaction_id, cl.lease_status,
                           cl.osiv_extended, cl.has_lock_wait, cl.start_offset_nanos, cl.end_offset_nanos,
                           COALESCE(a.start_offset_nanos, cl.start_offset_nanos) AS acquire_start_nanos,
                           t.end_offset_nanos AS tx_end_nanos, a.pool_name, cl.post_tx_idle_hold
                    FROM connection_leases cl
                    LEFT JOIN acquire_attempts a ON a.capture_id = cl.capture_id AND a.acquire_attempt_id = cl.acquire_attempt_id
                    LEFT JOIN transactions t ON t.capture_id = cl.capture_id AND t.transaction_id = cl.acquired_transaction_id
                    WHERE cl.capture_id = ? AND cl.end_offset_nanos >= ? AND cl.start_offset_nanos <= ?
                    """);
            if (routeFilter != null && !routeFilter.isBlank()) {
                sql.append(" AND cl.route_template = ?");
            }
            if (poolFilter != null && !poolFilter.isBlank()) {
                sql.append(" AND a.pool_name = ?");
            }
            if (onlyContended) {
                sql.append("""
                         AND (cl.has_lock_wait = 1 OR cl.osiv_extended = 1 OR cl.post_tx_idle_hold = 1
                              OR EXISTS (SELECT 1 FROM lock_wait_edges e
                                         WHERE e.capture_id = cl.capture_id AND e.blocker_lease_id = cl.lease_id))
                        """);
            }
            sql.append(" ORDER BY cl.start_offset_nanos ASC LIMIT ?");

            record RawLease(long leaseId, long acquireAttemptId, long connId, String route, String poolName,
                            Long reqId, Long txId, Long txEnd, String status, boolean osiv, boolean lock,
                            long start, long end, long acquireStart, boolean postTxIdle) {}
            List<RawLease> fetched = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                int idx = 1;
                ps.setString(idx++, captureId);
                ps.setLong(idx++, winFrom);
                ps.setLong(idx++, winTo);
                if (routeFilter != null && !routeFilter.isBlank()) {
                    ps.setString(idx++, routeFilter);
                }
                if (poolFilter != null && !poolFilter.isBlank()) {
                    ps.setString(idx++, poolFilter);
                }
                ps.setInt(idx, maxLeases + 1);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long connId = rs.getLong(3);
                        boolean nullConn = rs.wasNull();
                        fetched.add(new RawLease(
                                rs.getLong(1), rs.getLong(2), nullConn ? -1L : connId,
                                rs.getString(4), rs.getString(14), readNullableLong(rs, 5), readNullableLong(rs, 6),
                                readNullableLong(rs, 13), rs.getString(7),
                                rs.getInt(8) != 0, rs.getInt(9) != 0,
                                rs.getLong(10), rs.getLong(11), rs.getLong(12), rs.getInt(15) != 0));
                    }
                }
            }
            boolean truncated = fetched.size() > maxLeases;
            if (truncated) {
                fetched = fetched.subList(0, maxLeases);
            }
            Set<Long> idSet = new LinkedHashSet<>(fetched.size());
            for (RawLease r : fetched) {
                idSet.add(r.leaseId());
            }

            Map<Long, List<TimelineSliceView>> slicesByLease = new HashMap<>();
            if (!idSet.isEmpty()) {
                String sliceSql = """
                        SELECT lease_id, attribution, start_offset_nanos, end_offset_nanos
                        FROM lease_time_slices
                        WHERE capture_id = ? AND end_offset_nanos >= ? AND start_offset_nanos <= ?
                        ORDER BY lease_id ASC, slice_order ASC
                        """;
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

            Map<Long, List<TimelineLeaseView>> rawByConn = new TreeMap<>();
            for (RawLease r : fetched) {
                TimelineLeaseView view = new TimelineLeaseView(
                        r.leaseId(), r.acquireAttemptId(), r.acquireStart(), r.start(), r.end(),
                        r.route(), r.poolName(), r.reqId(), r.txId(), r.txEnd(), r.status(), r.osiv(), r.lock(),
                        List.copyOf(slicesByLease.getOrDefault(r.leaseId(), List.of())), r.postTxIdle());
                rawByConn.computeIfAbsent(r.connId(), ignored -> new ArrayList<>()).add(view);
            }

            List<TimelineLaneView> lanes = new ArrayList<>(rawByConn.size());
            int fallbackSlot = slotByConn.size();
            for (Map.Entry<Long, List<TimelineLeaseView>> entry : rawByConn.entrySet()) {
                Integer mapped = slotByConn.get(entry.getKey());
                int slot = mapped != null ? mapped : fallbackSlot++;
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
                        String route = rs.getString(4) == null ? null : rs.getString(3) + " " + rs.getString(4);
                        failed.add(new FailedAcquireView(rs.getLong(1), readNullableLong(rs, 2), route,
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
                        if (rs.getInt(3) != 0 && prevEnd >= 0L && s > prevEnd
                                && s >= winFrom && prevEnd <= winTo) {
                            pollGaps.add(new PollGapView(prevEnd, s));
                        }
                        prevEnd = e;
                    }
                }
            }

            return Optional.of(new TimelineView(duration, winFrom, winTo, truncated,
                    List.copyOf(availablePools), lanes, failed, pollGaps));
        });
    }

    Optional<LeaseDetailView> findLeaseDetail(String captureId, long leaseId) {
        return cm.withReader(conn -> {
            String leaseSql = """
                    SELECT cl.lease_id, cl.acquire_attempt_id, cl.mysql_connection_id, cl.mysql_session_status,
                           cl.acquired_request_id, cl.acquired_transaction_id, cl.route_template, cl.lease_status,
                           cl.has_overlapping_events, cl.osiv_extended, cl.has_lock_wait,
                           cl.start_offset_nanos, cl.end_offset_nanos, cl.duration_nanos,
                           COALESCE(a.wait_duration_nanos, 0), cl.call_site, cl.post_tx_idle_hold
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
                    Long connId = readNullableLong(rs, 3);
                    Long acqReqId = readNullableLong(rs, 5);
                    Long acqTxId = readNullableLong(rs, 6);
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
                                slices.add(new LeaseTimeSliceRecord(srs.getLong(1), srs.getInt(2),
                                        AttributionCategory.valueOf(srs.getString(3)), readNullableLong(srs, 4),
                                        srs.getLong(5), srs.getLong(6), srs.getLong(7)));
                            }
                        }
                    }
                    List<JdbcOperationRecord> ops = new ArrayList<>();
                    try (PreparedStatement opsPs = conn.prepareStatement("""
                            SELECT jo.event_id, jo.lease_id, jo.request_id, jo.transaction_id, jo.sql_fingerprint,
                                   COALESCE(sf.sql_template, jo.sql_template),
                                   jo.sql_kind, jo.category, jo.jdbc_method, jo.rollback_scope, jo.outcome, jo.error_class,
                                   jo.sql_state, jo.vendor_code, jo.start_offset_nanos, jo.end_offset_nanos, jo.duration_nanos
                            FROM jdbc_operations jo
                            LEFT JOIN sql_fingerprints sf
                              ON sf.capture_id = jo.capture_id AND sf.sql_fingerprint = jo.sql_fingerprint
                            WHERE jo.capture_id = ? AND jo.lease_id = ? ORDER BY jo.start_offset_nanos ASC
                            """)) {
                        opsPs.setString(1, captureId);
                        opsPs.setLong(2, leaseId);
                        try (ResultSet ors = opsPs.executeQuery()) {
                            while (ors.next()) {
                                ops.add(new JdbcOperationRecord(ors.getLong(1), ors.getLong(2),
                                        readNullableLong(ors, 3), readNullableLong(ors, 4),
                                        ors.getString(5), ors.getString(6), ors.getString(7), ors.getString(8),
                                        ors.getString(9), ors.getString(10), ors.getString(11), ors.getString(12),
                                        ors.getString(13), readNullableInt(ors, 14),
                                        ors.getLong(15), ors.getLong(16), ors.getLong(17)));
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
                            rs.getString(16),
                            slices, ops, edges, rs.getInt(17) != 0));
                }
            }
        });
    }

    List<SqlHotspotView> findSqlHotspots(String captureId, String sortBy, int nPlusOneThreshold) {
        int threshold = Math.max(2, nPlusOneThreshold <= 0 ? CaptureAnalyzer.DEFAULT_N_PLUS_ONE_THRESHOLD : nPlusOneThreshold);
        return cm.withReader(conn -> {
            List<SqlHotspotRecord> raw = loadSqlHotspots(conn, captureId, threshold);
            List<SqlHotspotView> views = new ArrayList<>(raw.size());
            for (SqlHotspotRecord r : raw) {
                views.add(new SqlHotspotView(
                        r.sqlFingerprint(), r.sqlKind(), r.sqlTemplate(), r.executionCount(),
                        round2(r.totalDurationNanos() / NANOS_PER_MS),
                        round2(r.avgDurationNanos() / NANOS_PER_MS),
                        round2(r.p95DurationNanos() / NANOS_PER_MS),
                        r.maxPerLeaseRepeat(), r.nPlusOneSuspectedLeases(),
                        r.affectedRoutes(), r.sampleLeaseIds(),
                        r.maxPerRequestRepeat(), r.nPlusOneSuspectedRequests()));
            }
            Comparator<SqlHotspotView> cmp = switch (sortBy == null ? "totalTime" : sortBy) {
                case "count" -> Comparator.comparingLong(SqlHotspotView::executionCount).reversed();
                case "p95" -> Comparator.comparingDouble(SqlHotspotView::p95DurationMs).reversed();
                case "nPlusOne" -> Comparator.comparingInt((SqlHotspotView v) ->
                        Math.max(v.nPlusOneSuspectedLeases(), v.nPlusOneSuspectedRequests()))
                        .thenComparingInt(SqlHotspotView::maxPerRequestRepeat).reversed();
                default -> Comparator.comparingDouble(SqlHotspotView::totalDurationMs).reversed();
            };
            views.sort(cmp);
            return views;
        });
    }

    Optional<LockContentionView> findLocks(String captureId) {
        return cm.withReader(conn -> {
            Integer configuredIntervalMs;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT lock_poll_interval_ms FROM capture_runs WHERE capture_id = ?")) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    configuredIntervalMs = readNullableInt(rs, 1);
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
            return Optional.of(LockCorrelationEngine.buildView(configuredIntervalMs, samples, edges, routeByLease));
        });
    }

    CompareReport compare(String baseCaptureId, String targetCaptureId) {
        return cm.withReader(conn -> {
            CaptureOverview base = buildOverview(conn, baseCaptureId)
                    .orElseThrow(() -> new NoSuchElementException("Capture not found: " + baseCaptureId));
            CaptureOverview target = buildOverview(conn, targetCaptureId)
                    .orElseThrow(() -> new NoSuchElementException("Capture not found: " + targetCaptureId));
            List<SqlHotspotRecord> baseSql = loadSqlHotspots(conn, baseCaptureId, CaptureAnalyzer.DEFAULT_N_PLUS_ONE_THRESHOLD);
            List<SqlHotspotRecord> targetSql = loadSqlHotspots(conn, targetCaptureId, CaptureAnalyzer.DEFAULT_N_PLUS_ONE_THRESHOLD);
            return CompareEngine.compare(base, baseSql, target, targetSql);
        });
    }

    Optional<String> exportPerfetto(String captureId) {
        return cm.withReader(conn -> {
            try (PreparedStatement check = conn.prepareStatement("SELECT 1 FROM capture_runs WHERE capture_id = ?")) {
                check.setString(1, captureId);
                try (ResultSet rs = check.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                }
            }
            List<ConnectionLeaseRecord> leases = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT lease_id, acquire_attempt_id, mysql_connection_id, mysql_session_status,
                           acquired_request_id, acquired_transaction_id, route_template, lease_status,
                           has_overlapping_events, osiv_extended, has_lock_wait,
                           start_offset_nanos, end_offset_nanos, duration_nanos, call_site, post_tx_idle_hold
                    FROM connection_leases
                    WHERE capture_id = ?
                    ORDER BY start_offset_nanos ASC, lease_id ASC
                    """)) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        leases.add(new ConnectionLeaseRecord(
                                rs.getLong(1), rs.getLong(2), readNullableLong(rs, 3), rs.getString(4),
                                readNullableLong(rs, 5), readNullableLong(rs, 6), rs.getString(7), rs.getString(8),
                                rs.getInt(9) != 0, rs.getInt(10) != 0, rs.getInt(11) != 0,
                                rs.getLong(12), rs.getLong(13), rs.getLong(14), rs.getString(15), rs.getInt(16) != 0));
                    }
                }
            }
            List<LeaseTimeSliceRecord> slices = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT lease_id, slice_order, attribution, source_event_id,
                           start_offset_nanos, end_offset_nanos, duration_nanos
                    FROM lease_time_slices
                    WHERE capture_id = ?
                    ORDER BY lease_id ASC, slice_order ASC
                    """)) {
                ps.setString(1, captureId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        slices.add(new LeaseTimeSliceRecord(
                                rs.getLong(1), rs.getInt(2), AttributionCategory.valueOf(rs.getString(3)),
                                readNullableLong(rs, 4), rs.getLong(5), rs.getLong(6), rs.getLong(7)));
                    }
                }
            }
            return Optional.of(PerfettoExporter.export(leases, slices));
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
                            List.of(), List.of(), 0, 0));
                }
            }
        }
        if (base.isEmpty()) {
            return List.of();
        }
        Map<String, Set<String>> routesByFp = new HashMap<>();
        Map<String, Map<Long, Integer>> repeatByFp = new HashMap<>();
        Map<String, Map<Long, Integer>> requestRepeatByFp = new HashMap<>();
        Map<String, Map<Long, Set<Long>>> requestLeasesByFp = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT jo.sql_fingerprint, jo.lease_id, cl.route_template, COUNT(*),
                       COALESCE(jo.request_id, cl.acquired_request_id) AS req_id
                FROM jdbc_operations jo
                LEFT JOIN connection_leases cl ON cl.capture_id = jo.capture_id AND cl.lease_id = jo.lease_id
                WHERE jo.capture_id = ? AND jo.category = 'JDBC_EXECUTE' AND jo.sql_fingerprint IS NOT NULL
                GROUP BY jo.sql_fingerprint, jo.lease_id, cl.route_template, req_id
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
                    Long requestId = readNullableLong(rs, 5);
                    if (requestId != null) {
                        requestRepeatByFp.computeIfAbsent(fp, ignored -> new LinkedHashMap<>())
                                .merge(requestId, cnt, Integer::sum);
                        requestLeasesByFp.computeIfAbsent(fp, ignored -> new HashMap<>())
                                .computeIfAbsent(requestId, ignored -> new LinkedHashSet<>()).add(leaseId);
                    }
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
                if ("SELECT".equals(r.sqlKind()) && entry.getValue() >= threshold) {
                    suspected++;
                    if (samples.size() < 10) {
                        samples.add(entry.getKey());
                    }
                }
            }
            int maxRequestRepeat = 0;
            int suspectedRequests = 0;
            Set<Long> requestSamples = new LinkedHashSet<>();
            for (Map.Entry<Long, Integer> entry
                    : requestRepeatByFp.getOrDefault(r.sqlFingerprint(), Map.of()).entrySet()) {
                maxRequestRepeat = Math.max(maxRequestRepeat, entry.getValue());
                if ("SELECT".equals(r.sqlKind()) && entry.getValue() >= threshold) {
                    suspectedRequests++;
                    requestSamples.addAll(requestLeasesByFp.get(r.sqlFingerprint()).get(entry.getKey()));
                }
            }
            if (samples.isEmpty()) {
                requestSamples.stream().limit(10).forEach(samples::add);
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
                    List.copyOf(samples), maxRequestRepeat, suspectedRequests));
        }
        return enriched;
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
        return new LockWaitEdgeRecord(
                rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                readNullableLong(rs, 5), readNullableLong(rs, 6), rs.getString(7), rs.getString(8),
                readNullableLong(rs, 9), readNullableLong(rs, 10), rs.getString(11), rs.getString(12),
                rs.getString(13), rs.getString(14), rs.getString(15),
                rs.getString(16), rs.getString(17), rs.getString(18));
    }

    private static long scalarLong(Connection conn, String sql, String captureId, Object... extraParams) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, captureId);
            for (int i = 0; i < extraParams.length; i++) {
                ps.setObject(i + 2, extraParams[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
