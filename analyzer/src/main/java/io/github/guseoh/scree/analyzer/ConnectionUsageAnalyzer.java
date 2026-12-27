package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.ConnectionWarning;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Finds requests that use the pool in a risky way, grouped by route:
 * borrowing many times, holding several connections of one pool at once, and calling remote services inside
 * a transaction. Shared by the offline analyzer and the SQLite store so both report the same numbers.
 */
public final class ConnectionUsageAnalyzer {
    /** A request that borrows this many leases or more is reported. */
    public static final int REPEATED_ACQUIRE_THRESHOLD = 5;
    /** A request that holds this many leases of one pool at the same time or more is reported. */
    public static final int CONCURRENT_LEASE_THRESHOLD = 2;
    public static final String REPEATED_ACQUIRE = "REPEATED_ACQUIRE";
    public static final String CONCURRENT_LEASES = "CONCURRENT_LEASES";
    public static final String EXTERNAL_IO_IN_TX = "EXTERNAL_IO_IN_TX";
    private static final int MAX_WARNINGS_PER_TYPE = 10;
    private static final double NANOS_PER_MS = 1_000_000.0;

    private ConnectionUsageAnalyzer() {}

    public record LeaseUse(long leaseId, Long requestId, String route, String poolName,
                           long startOffsetNanos, long endOffsetNanos) {}

    /** One remote call as attached to one lease; a call made while several leases are held appears once per lease. */
    public record ExternalCall(long eventId, long leaseId, Long requestId, Long transactionId, String route,
                               String target, long durationNanos) {}

    public record Result(long repeatedAcquireRequests, long concurrentLeaseRequests, long externalIoInTxCalls,
                         List<ConnectionWarning> warnings) {}

    public static Result analyze(Collection<LeaseUse> leases, Collection<ExternalCall> externalCalls) {
        Map<Long, List<LeaseUse>> byRequest = new LinkedHashMap<>();
        for (LeaseUse lease : leases) {
            if (lease.requestId() != null) {
                byRequest.computeIfAbsent(lease.requestId(), ignored -> new ArrayList<>()).add(lease);
            }
        }
        long repeatedRequests = 0L;
        long concurrentRequests = 0L;
        Map<String, LeaseGroup> repeated = new LinkedHashMap<>();
        Map<String, LeaseGroup> concurrent = new LinkedHashMap<>();
        for (List<LeaseUse> used : byRequest.values()) {
            String route = used.stream().map(LeaseUse::route).filter(Objects::nonNull).findFirst().orElse(null);
            if (used.size() >= REPEATED_ACQUIRE_THRESHOLD) {
                repeatedRequests++;
                repeated.computeIfAbsent(route, ignored -> new LeaseGroup())
                        .add(used.size(), used.getFirst().leaseId());
            }
            Overlap overlap = maxOverlapInOnePool(used);
            if (overlap.count() >= CONCURRENT_LEASE_THRESHOLD) {
                concurrentRequests++;
                concurrent.computeIfAbsent(route, ignored -> new LeaseGroup()).add(overlap.count(), overlap.leaseId());
            }
        }

        Set<Long> seenCalls = new LinkedHashSet<>();
        Map<List<String>, CallGroup> calls = new LinkedHashMap<>();
        for (ExternalCall call : externalCalls) {
            if (call.transactionId() == null || !seenCalls.add(call.eventId())) {
                continue;
            }
            String host = hostOf(call.target());
            List<String> key = new ArrayList<>(2);
            key.add(call.route());
            key.add(host);
            calls.computeIfAbsent(key, ignored -> new CallGroup(call.route(), host)).add(call);
        }

        List<ConnectionWarning> warnings = new ArrayList<>();
        appendLeaseWarnings(warnings, CONCURRENT_LEASES, concurrent);
        calls.values().stream()
                .sorted(Comparator.comparingLong((CallGroup g) -> g.totalNanos).reversed())
                .limit(MAX_WARNINGS_PER_TYPE)
                .forEach(g -> warnings.add(new ConnectionWarning(
                        EXTERNAL_IO_IN_TX, g.route, g.callsByRequest.size(),
                        g.callsByRequest.values().stream().mapToInt(Integer::intValue).max().orElse(0),
                        g.leaseId, g.host, g.calls, Math.round(g.totalNanos / NANOS_PER_MS * 100.0) / 100.0)));
        appendLeaseWarnings(warnings, REPEATED_ACQUIRE, repeated);
        return new Result(repeatedRequests, concurrentRequests, seenCalls.size(), List.copyOf(warnings));
    }

    private static void appendLeaseWarnings(List<ConnectionWarning> out, String type, Map<String, LeaseGroup> groups) {
        groups.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, LeaseGroup> e) -> e.getValue().requests).reversed())
                .limit(MAX_WARNINGS_PER_TYPE)
                .forEach(e -> out.add(new ConnectionWarning(type, e.getKey(), e.getValue().requests,
                        e.getValue().max, e.getValue().leaseId, null, 0L, 0.0)));
    }

    /**
     * Counts leases of the same pool held at the same time. Leases of different pools cannot exhaust each other,
     * so a primary and a replica connection held together are not reported.
     */
    private static Overlap maxOverlapInOnePool(List<LeaseUse> used) {
        if (used.size() < CONCURRENT_LEASE_THRESHOLD) {
            return new Overlap(used.size(), used.getFirst().leaseId());
        }
        List<LeaseUse> ordered = new ArrayList<>(used);
        ordered.sort(Comparator.comparingLong(LeaseUse::startOffsetNanos).thenComparingLong(LeaseUse::leaseId));
        Map<String, List<LeaseUse>> heldByPool = new HashMap<>();
        Overlap best = new Overlap(0, ordered.getFirst().leaseId());
        for (LeaseUse lease : ordered) {
            List<LeaseUse> held = heldByPool.computeIfAbsent(lease.poolName(), ignored -> new ArrayList<>());
            held.removeIf(open -> open.endOffsetNanos() <= lease.startOffsetNanos());
            held.add(lease);
            if (held.size() > best.count()) {
                best = new Overlap(held.size(), lease.leaseId());
            }
        }
        return best;
    }

    /** Targets are stored as {@code host/path [status]}; paths may contain ids, so calls are grouped by host. */
    private static String hostOf(String target) {
        if (target == null || target.isBlank()) {
            return "unknown";
        }
        int slash = target.indexOf('/');
        return slash <= 0 ? target : target.substring(0, slash);
    }

    private record Overlap(int count, long leaseId) {}

    private static final class LeaseGroup {
        long requests;
        int max;
        Long leaseId;

        void add(int count, long sampleLeaseId) {
            requests++;
            if (count > max) {
                max = count;
                leaseId = sampleLeaseId;
            }
        }
    }

    private static final class CallGroup {
        final String route;
        final String host;
        final Map<Long, Integer> callsByRequest = new HashMap<>();
        long calls;
        long totalNanos;
        long longestNanos = -1L;
        Long leaseId;

        CallGroup(String route, String host) {
            this.route = route;
            this.host = host;
        }

        void add(ExternalCall call) {
            calls++;
            totalNanos += call.durationNanos();
            if (call.requestId() != null) {
                callsByRequest.merge(call.requestId(), 1, Integer::sum);
            }
            if (call.durationNanos() > longestNanos) {
                longestNanos = call.durationNanos();
                leaseId = call.leaseId();
            }
        }
    }
}
