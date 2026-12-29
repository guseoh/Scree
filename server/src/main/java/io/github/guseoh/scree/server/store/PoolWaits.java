package io.github.guseoh.scree.server.store;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

/** Completed attempts only. Intersections identify possible holders, not queue ordering. */
public final class PoolWaits {
    private PoolWaits() {}
    private static final JsonMapper JSON = new JsonMapper();

    public record Pool(String name, Integer capacity, int peak, long failures, double p95Ms, List<Wait> waits) {}
    public record Wait(long attemptId, Long requestId, String route, boolean failed, double ms, List<Holder> holders) {}
    public record Holder(long leaseId, String route, boolean sameRequest, double overlapMs) {}
    private record Attempt(long id, Long request, String route, long start, long end, boolean failed,
                           Long lease, long heldUntil) {
        long duration() { return end - start; }
    }

    static List<Pool> load(Connection conn, String id) throws SQLException {
        Map<String, Integer> limits = new TreeMap<>();
        try (var ps = conn.prepareStatement("SELECT pool_limits, pool_name, max_pool_size FROM capture_runs WHERE capture_id=?")) {
            ps.setString(1, id);
            try (var r = ps.executeQuery()) {
                if (!r.next()) return List.of();
                if (r.getString(1) != null) {
                    limits.putAll(JSON.readValue(r.getString(1), new TypeReference<Map<String, Integer>>() {}));
                }
                String name = r.getString(2);
                if (limits.isEmpty() && name != null && !name.contains(" (+") && r.getInt(3) > 0) {
                    limits.put(name, r.getInt(3));
                }
            }
        }
        Map<String, List<Attempt>> groups = new TreeMap<>(Comparator.nullsLast(Comparator.naturalOrder()));
        limits.keySet().forEach(name -> groups.put(name, new ArrayList<>()));
        try (var ps = conn.prepareStatement("""
                SELECT a.pool_name, a.acquire_attempt_id, a.request_id, r.http_method || ' ' || r.route_template,
                       a.start_offset_nanos, a.end_offset_nanos, a.outcome, a.lease_id, l.end_offset_nanos
                FROM acquire_attempts a
                LEFT JOIN http_requests r ON r.capture_id=a.capture_id AND r.request_id=a.request_id
                LEFT JOIN connection_leases l ON l.capture_id=a.capture_id AND l.lease_id=a.lease_id
                WHERE a.capture_id=? ORDER BY a.acquire_attempt_id
                """)) {
            ps.setString(1, id);
            try (var r = ps.executeQuery()) {
                while (r.next()) {
                    groups.computeIfAbsent(r.getString(1), ignored -> new ArrayList<>()).add(new Attempt(
                            r.getLong(2), SqliteConnectionManager.readNullableLong(r, 3), r.getString(4),
                            r.getLong(5), r.getLong(6), "FAILURE".equals(r.getString(7)),
                            SqliteConnectionManager.readNullableLong(r, 8), r.getLong(9)));
                }
            }
        }
        List<Pool> pools = new ArrayList<>();
        groups.forEach((name, attempts) -> {
            var leases = attempts.stream().filter(a -> a.lease != null && a.heldUntil > a.end).toList();
            int peak = CaptureAnalyzer.computePeakActiveLeases(leases.stream()
                    .map(a -> new long[]{a.end, a.heldUntil}).toList());
            double p95 = CaptureAnalyzer.percentiles(attempts.stream().map(a -> a.duration() / 1e6).toList()).p95();
            var waits = attempts.stream().filter(a -> a.failed || a.duration() > 0)
                    .sorted(Comparator.comparing(Attempt::failed).thenComparingLong(Attempt::duration).reversed())
                    .limit(10).map(a -> new Wait(a.id, a.request, a.route, a.failed, a.duration() / 1e6,
                            name == null ? List.of() : overlaps(a, leases))).toList();
            pools.add(new Pool(name, name == null ? null : limits.get(name), peak,
                    attempts.stream().filter(Attempt::failed).count(), p95, waits));
        });
        return pools;
    }

    private static List<Holder> overlaps(Attempt wait, List<Attempt> leases) {
        return leases.stream().filter(l -> l.end < wait.end && l.heldUntil > wait.start && wait.start < wait.end)
                .map(l -> new Holder(l.lease, l.route, wait.request != null && wait.request.equals(l.request),
                        (Math.min(wait.end, l.heldUntil) - Math.max(wait.start, l.end)) / 1e6))
                .sorted(Comparator.comparingDouble(Holder::overlapMs).reversed()).limit(10).toList();
    }
}
