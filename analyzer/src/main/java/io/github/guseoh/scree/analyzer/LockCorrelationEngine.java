package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.ConnectionLeaseRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LockPollSampleRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LockWaitEdgeRecord;
import io.github.guseoh.scree.core.event.LockPollSampleEvent;
import io.github.guseoh.scree.core.event.LockWaitObservedEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Correlates MySQL Performance Schema lock wait observations with connection leases by matching
 * physical session ID (PROCESSLIST_ID) and overlapping poll window.
 * Preserves POLL_GAP blind spots and ambiguous/unmatched mappings without subtracting lock time from SQL.
 */
public final class LockCorrelationEngine {
    private LockCorrelationEngine() {}

    public static CorrelationResult correlate(List<LockPollSampleEvent> pollEvents,
                                              List<LockWaitObservedEvent> lockEvents,
                                              Map<Long, List<ConnectionLeaseRecord>> leasesBySession,
                                              int configuredIntervalMs) {
        List<LockPollSampleEvent> sortedPolls = new ArrayList<>(pollEvents);
        sortedPolls.sort(Comparator.comparingLong(LockPollSampleEvent::startOffsetNanos));

        long gapThresholdNanos = Math.max(1L, configuredIntervalMs) * 2L * 1_000_000L;
        List<LockPollSampleRecord> samples = new ArrayList<>(sortedPolls.size());
        Map<Long, LockPollSampleRecord> pollById = new HashMap<>();
        LockPollSampleEvent prev = null;
        for (LockPollSampleEvent p : sortedPolls) {
            boolean gapBefore = prev != null && (p.startOffsetNanos() - prev.endOffsetNanos()) >= gapThresholdNanos;
            LockPollSampleRecord rec = new LockPollSampleRecord(
                    p.pollId(), p.startOffsetNanos(), p.endOffsetNanos(), p.durationNanos(),
                    p.waitRowCount(), gapBefore, p.outcome());
            samples.add(rec);
            pollById.put(rec.pollId(), rec);
            prev = p;
        }

        List<LockWaitEdgeRecord> edges = new ArrayList<>(lockEvents.size());
        Set<Long> contendedLeaseIds = new HashSet<>();
        long edgeSeq = 0L;
        for (LockWaitObservedEvent w : lockEvents) {
            LockPollSampleRecord sample = pollById.get(w.pollId());
            long pollStart = sample != null ? sample.startOffsetNanos() : w.startOffsetNanos();
            long pollEnd = sample != null ? sample.endOffsetNanos() : w.endOffsetNanos();
            MatchResult waiter = matchLease(leasesBySession, w.waiterConnId(), pollStart, pollEnd);
            MatchResult blocker = matchLease(leasesBySession, w.blockerConnId(), pollStart, pollEnd);
            if (waiter.leaseId() != null) {
                contendedLeaseIds.add(waiter.leaseId());
            }
            edges.add(new LockWaitEdgeRecord(
                    ++edgeSeq, w.pollId(), w.waiterConnId(), w.blockerConnId(),
                    w.waiterThreadId(), w.blockerThreadId(), w.waiterTrxId(), w.blockerTrxId(),
                    waiter.leaseId(), blocker.leaseId(),
                    waiter.status(), blocker.status(),
                    w.lockSchema(), w.lockTable(), w.lockIndex(),
                    w.lockType(), w.lockMode(), w.lockStatus()));
        }
        return new CorrelationResult(List.copyOf(samples), List.copyOf(edges), Set.copyOf(contendedLeaseIds));
    }

    /** Builds the aggregated node/edge graph view matching GET /api/captures/{id}/locks. */
    public static LockContentionView buildView(Integer configuredIntervalMs,
                                               List<LockPollSampleRecord> samples,
                                               List<LockWaitEdgeRecord> edges,
                                               Map<Long, String> routeByLeaseId) {
        List<LockPollSampleRecord> sortedSamples = new ArrayList<>(samples);
        sortedSamples.sort(Comparator.comparingLong(LockPollSampleRecord::startOffsetNanos));

        long failedCount = 0L;
        List<PollGap> gaps = new ArrayList<>();
        Map<Long, LockPollSampleRecord> sampleById = new HashMap<>();
        long prevEnd = -1L;
        for (LockPollSampleRecord s : sortedSamples) {
            sampleById.put(s.pollId(), s);
            if ("FAILURE".equals(s.outcome())) {
                failedCount++;
            }
            if (s.pollGapBefore() && prevEnd >= 0L && s.startOffsetNanos() > prevEnd) {
                gaps.add(new PollGap(prevEnd, s.startOffsetNanos()));
            }
            prevEnd = s.endOffsetNanos();
        }

        boolean enabled = configuredIntervalMs != null || !sortedSamples.isEmpty();
        PollingSummary polling = new PollingSummary(
                enabled, configuredIntervalMs, sortedSamples.size(), failedCount, List.copyOf(gaps));

        Map<String, LockNodeView> nodes = new LinkedHashMap<>();
        Map<String, EdgeAccum> edgeAccums = new LinkedHashMap<>();

        Map<Long, Map<String, Set<String>>> graphsByPoll = new LinkedHashMap<>();
        for (LockWaitEdgeRecord e : edges) {
            LockNodeView waiterNode = buildNode(e.waiterLeaseId(), e.waiterConnId(), e.waiterMappingStatus(), routeByLeaseId);
            LockNodeView blockerNode = buildNode(e.blockerLeaseId(), e.blockerConnId(), e.blockerMappingStatus(), routeByLeaseId);
            nodes.putIfAbsent(waiterNode.nodeId(), waiterNode);
            nodes.putIfAbsent(blockerNode.nodeId(), blockerNode);

            LockPollSampleRecord sample = sampleById.get(e.pollId());
            if (sample != null && "SUCCESS".equals(sample.outcome())) {
                graphsByPoll.computeIfAbsent(e.pollId(), ignored -> new LinkedHashMap<>())
                        .computeIfAbsent(waiterNode.nodeId(), ignored -> new LinkedHashSet<>())
                        .add(blockerNode.nodeId());
            }
            Long observedAt = sample != null ? sample.startOffsetNanos() : null;
            String key = waiterNode.nodeId() + "->" + blockerNode.nodeId() + "|"
                    + nullToEmpty(e.lockTable()) + "|" + nullToEmpty(e.lockIndex()) + "|"
                    + nullToEmpty(e.lockType()) + "|" + nullToEmpty(e.lockMode());
            EdgeAccum acc = edgeAccums.computeIfAbsent(key, ignored -> new EdgeAccum(
                    waiterNode.nodeId(), blockerNode.nodeId(),
                    e.waiterMappingStatus(), e.blockerMappingStatus(),
                    e.lockTable(), e.lockIndex(), e.lockType(), e.lockMode()));
            acc.observedSamples++;
            if (observedAt != null) {
                if (!acc.hasTimestamp || observedAt < acc.firstObservedNanos) {
                    acc.firstObservedNanos = observedAt;
                }
                if (!acc.hasTimestamp || observedAt > acc.lastObservedNanos) {
                    acc.lastObservedNanos = observedAt;
                }
                acc.hasTimestamp = true;
            }
        }

        List<LockEdgeAggregateView> aggregatedEdges = new ArrayList<>(edgeAccums.size());
        for (EdgeAccum acc : edgeAccums.values()) {
            aggregatedEdges.add(new LockEdgeAggregateView(
                    acc.waiterNodeId, acc.blockerNodeId,
                    acc.waiterStatus, acc.blockerStatus,
                    acc.lockTable, acc.lockIndex, acc.lockType, acc.lockMode,
                    acc.observedSamples, acc.firstObservedNanos, acc.lastObservedNanos));
        }
        aggregatedEdges.sort(Comparator.comparingInt(LockEdgeAggregateView::observedSamples).reversed());

        // Aggregate frequencies across time, but only infer dependencies within a single snapshot.
        Set<String> rootBlockers = new LinkedHashSet<>();
        List<List<String>> cycles = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        for (Map<String, Set<String>> adj : graphsByPoll.values()) {
            for (Set<String> blockers : adj.values()) {
                for (String blocker : blockers) {
                    if (!adj.containsKey(blocker)) {
                        rootBlockers.add(blocker);
                    }
                }
            }
            detectDeadlockCycles(adj, cycles, seenKeys);
        }

        return new LockContentionView(polling, List.copyOf(nodes.values()), List.copyOf(aggregatedEdges),
                List.copyOf(rootBlockers), List.copyOf(cycles));
    }

    private static void detectDeadlockCycles(Map<String, Set<String>> adj, List<List<String>> cycles,
                                             Set<String> seenKeys) {
        for (String start : adj.keySet()) {
            List<String> path = new ArrayList<>();
            Set<String> onStack = new HashSet<>();
            dfsCycles(start, adj, path, onStack, cycles, seenKeys);
        }
    }

    private static void dfsCycles(String curr, Map<String, Set<String>> adj, List<String> path,
                                  Set<String> onStack, List<List<String>> cycles, Set<String> seenKeys) {
        path.add(curr);
        onStack.add(curr);
        for (String next : adj.getOrDefault(curr, Set.of())) {
            int idx = path.indexOf(next);
            if (idx >= 0) {
                List<String> rawCycle = new ArrayList<>(path.subList(idx, path.size()));
                String canonical = canonicalizeCycle(rawCycle);
                if (seenKeys.add(canonical)) {
                    cycles.add(List.copyOf(rawCycle));
                }
            } else if (!onStack.contains(next) && path.size() < 16) {
                dfsCycles(next, adj, path, onStack, cycles, seenKeys);
            }
        }
        path.removeLast();
        onStack.remove(curr);
    }

    private static String canonicalizeCycle(List<String> cycle) {
        if (cycle.isEmpty()) {
            return "";
        }
        int minIdx = 0;
        for (int i = 1; i < cycle.size(); i++) {
            if (cycle.get(i).compareTo(cycle.get(minIdx)) < 0) {
                minIdx = i;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cycle.size(); i++) {
            if (i > 0) sb.append("->");
            sb.append(cycle.get((minIdx + i) % cycle.size()));
        }
        return sb.toString();
    }

    private static LockNodeView buildNode(Long leaseId, long connId, String status, Map<Long, String> routeByLeaseId) {
        if ("MATCHED".equals(status) && leaseId != null) {
            return new LockNodeView("lease:" + leaseId, "LEASE", leaseId, connId, routeByLeaseId.get(leaseId));
        }
        if ("AMBIGUOUS".equals(status)) {
            return new LockNodeView("ambiguous:" + connId, "AMBIGUOUS_SESSION", null, connId, null);
        }
        return new LockNodeView("session:" + connId, "EXTERNAL_SESSION", null, connId, null);
    }

    private static MatchResult matchLease(Map<Long, List<ConnectionLeaseRecord>> leasesBySession,
                                          long connId, long pollStart, long pollEnd) {
        List<ConnectionLeaseRecord> candidates = leasesBySession.get(connId);
        if (candidates == null || candidates.isEmpty()) {
            return new MatchResult(null, "UNMATCHED");
        }
        List<ConnectionLeaseRecord> overlapping = new ArrayList<>();
        for (ConnectionLeaseRecord l : candidates) {
            if (l.startOffsetNanos() <= pollEnd && l.endOffsetNanos() >= pollStart) {
                overlapping.add(l);
            }
        }
        if (overlapping.size() == 1) {
            return new MatchResult(overlapping.getFirst().leaseId(), "MATCHED");
        }
        if (overlapping.size() > 1) {
            return new MatchResult(null, "AMBIGUOUS");
        }
        return new MatchResult(null, "UNMATCHED");
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private record MatchResult(Long leaseId, String status) {}

    public record CorrelationResult(
            List<LockPollSampleRecord> pollSamples,
            List<LockWaitEdgeRecord> lockEdges,
            Set<Long> contendedLeaseIds
    ) {}

    public record PollGap(long fromNanos, long toNanos) {}

    public record PollingSummary(
            boolean enabled,
            Integer configuredIntervalMs,
            long sampleCount,
            long failedSampleCount,
            List<PollGap> pollGaps
    ) {}

    public record LockNodeView(String nodeId, String kind, Long leaseId, long mysqlConnectionId, String route) {}

    public record LockEdgeAggregateView(
            String waiterNodeId,
            String blockerNodeId,
            String waiterMappingStatus,
            String blockerMappingStatus,
            String lockTable,
            String lockIndex,
            String lockType,
            String lockMode,
            int observedSamples,
            long firstObservedNanos,
            long lastObservedNanos
    ) {}

    public record LockContentionView(
            PollingSummary polling,
            List<LockNodeView> nodes,
            List<LockEdgeAggregateView> edges,
            List<String> rootBlockerNodeIds,
            List<List<String>> deadlockCycles
    ) {}

    private static final class EdgeAccum {
        final String waiterNodeId;
        final String blockerNodeId;
        final String waiterStatus;
        final String blockerStatus;
        final String lockTable;
        final String lockIndex;
        final String lockType;
        final String lockMode;
        int observedSamples;
        boolean hasTimestamp;
        long firstObservedNanos;
        long lastObservedNanos;

        EdgeAccum(String waiterNodeId, String blockerNodeId, String waiterStatus, String blockerStatus,
                  String lockTable, String lockIndex, String lockType, String lockMode) {
            this.waiterNodeId = waiterNodeId;
            this.blockerNodeId = blockerNodeId;
            this.waiterStatus = waiterStatus;
            this.blockerStatus = blockerStatus;
            this.lockTable = lockTable;
            this.lockIndex = lockIndex;
            this.lockType = lockType;
            this.lockMode = lockMode;
        }
    }
}
