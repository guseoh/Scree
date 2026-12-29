package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import java.util.*;

/** Compare the same controlled fixture at different cardinalities without collecting bind values. */
public final class QueryPatterns {
    private QueryPatterns() {}
    public record Key(String route, String fingerprint, String site, String kind) {}
    public record Point(int items, long requests, double callsPerRequest) {}
    public record Pattern(Key key, List<Point> points, String classification) {}

    public static List<Pattern> compare(Map<Integer, AnalyzedCapture> runs) {
        if (runs.size() < 3) throw new IllegalArgumentException("Supply at least three distinct input sizes");
        Map<Key, List<Point>> groups = new LinkedHashMap<>();
        for (var run : new TreeMap<>(runs).entrySet()) {
            var c = run.getValue();
            if (run.getKey() < 1 || !"COMPLETE".equals(c.run().completeness())
                    || c.run().sqlAnalysisFailures() > 0 || c.sqlHotspots().isEmpty()) {
                throw new IllegalArgumentException("Positive item counts and complete fingerprinted captures required");
            }
            Map<Long, String> routes = new HashMap<>();
            Map<String, Long> requests = new HashMap<>();
            for (var r : c.requests()) {
                if (r.routeTemplate() == null) continue;
                String route = r.httpMethod() + " " + r.routeTemplate();
                routes.put(r.requestId(), route);
                requests.merge(route, 1L, Long::sum);
            }
            Map<Long, String> sites = new HashMap<>();
            for (var s : c.sites()) if ("SQL".equals(s.kind())) sites.put(s.sourceId(), s.frame());
            Map<Long, Long> owners = new HashMap<>();
            for (var lease : c.leases()) owners.put(lease.leaseId(), lease.acquiredRequestId());
            Map<Key, Long> counts = new LinkedHashMap<>();
            for (var op : c.jdbcOperations()) {
                if (!"JDBC_EXECUTE".equals(op.category())) continue;
                if (op.sqlFingerprint() == null) throw new IllegalArgumentException("Missing SQL fingerprint");
                String route = routes.get(op.requestId() == null ? owners.get(op.leaseId()) : op.requestId());
                if (route != null) counts.merge(new Key(route, op.sqlFingerprint(), sites.get(op.eventId()),
                        op.sqlKind()), 1L, Long::sum);
            }
            counts.forEach((key, n) -> {
                long total = requests.get(key.route());
                groups.computeIfAbsent(key, ignored -> new ArrayList<>())
                        .add(new Point(run.getKey(), total, (double) n / total));
            });
        }
        return groups.entrySet().stream().map(e -> new Pattern(e.getKey(), List.copyOf(e.getValue()),
                classify(e.getKey().kind(), e.getValue(), runs.size()))).toList();
    }

    static String classify(String kind, List<Point> points, int expected) {
        if (points.size() != expected) return "INSUFFICIENT_EVIDENCE";
        double high = points.stream().mapToDouble(Point::callsPerRequest).max().orElse(0);
        if (high < 2) return "NO_REPEAT";
        if ("INSERT".equals(kind) || "UPDATE".equals(kind) || "DELETE".equals(kind)) return "REPEATED_WRITE";
        if (!"SELECT".equals(kind)) return "OTHER";
        if (points.stream().allMatch(p -> p.callsPerRequest() == high)) return "FIXED_REPEAT";
        for (int i = 1; i < points.size(); i++) {
            if (points.get(i).callsPerRequest() <= points.get(i - 1).callsPerRequest()) return "VARIABLE";
        }
        return "GROWING_SELECT_CANDIDATE";
    }
}
