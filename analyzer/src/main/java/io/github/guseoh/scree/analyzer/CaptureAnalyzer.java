package io.github.guseoh.scree.analyzer;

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
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.PercentileStats;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.PhysicalSessionRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.RouteSummary;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.SqlHotspotRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.TransactionRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;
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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Reconstructs HTTP requests, transactions, physical sessions, leases, exclusive time slices,
 * SQL/N+1 hotspots, and lock wait observations from a list or JSONL file of ScreeEvents.
 */
public final class CaptureAnalyzer {
    public static final int DEFAULT_N_PLUS_ONE_THRESHOLD = 5;
    private static final double NANOS_PER_MS = 1_000_000.0;

    private CaptureAnalyzer() {}

    public static AnalyzedCapture analyzeFile(Path eventsJsonl) throws IOException {
        return analyzeFile(eventsJsonl, DEFAULT_N_PLUS_ONE_THRESHOLD);
    }

    public static AnalyzedCapture analyzeFile(Path eventsJsonl, int nPlusOneThreshold) throws IOException {
        List<ScreeEvent> events = new ArrayList<>();
        for (String line : Files.readAllLines(eventsJsonl, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                events.add(JsonlEventParser.parseLine(line));
            }
        }
        return analyze(events, nPlusOneThreshold);
    }

    public static AnalyzedCapture analyze(List<ScreeEvent> events) {
        return analyze(events, DEFAULT_N_PLUS_ONE_THRESHOLD);
    }

    public static AnalyzedCapture analyze(List<ScreeEvent> events, int nPlusOneThreshold) {
        int threshold = Math.max(2, nPlusOneThreshold);
        CaptureStartEvent start = null;
        CaptureEndEvent end = null;
        long maxOffset = 0L;

        List<HttpRequestEvent> httpEvents = new ArrayList<>();
        Map<Long, List<TxBoundaryEvent>> txBoundaries = new HashMap<>();
        List<LeaseAcquireEvent> acquireEvents = new ArrayList<>();
        Map<Long, List<JdbcOperationRecord>> opsByLease = new HashMap<>();
        List<JdbcOperationRecord> allOps = new ArrayList<>();
        List<LockPollSampleEvent> pollEvents = new ArrayList<>();
        List<LockWaitObservedEvent> lockEvents = new ArrayList<>();

        for (ScreeEvent event : events) {
            if (event.endOffsetNanos() > maxOffset) {
                maxOffset = event.endOffsetNanos();
            }
            switch (event) {
                case CaptureStartEvent s -> start = s;
                case CaptureEndEvent e -> end = e;
                case HttpRequestEvent h -> httpEvents.add(h);
                case TxBoundaryEvent t -> {
                    if (t.transactionId() != null) {
                        txBoundaries.computeIfAbsent(t.transactionId(), ignored -> new ArrayList<>()).add(t);
                    }
                }
                case LeaseAcquireEvent a -> acquireEvents.add(a);
                case JdbcExecuteEvent ex -> addOp(allOps, opsByLease, new JdbcOperationRecord(
                        ex.eventId(), ex.leaseId(), ex.requestId(), ex.transactionId(),
                        ex.sqlFingerprint(), ex.sqlTemplate(), ex.sqlKind(),
                        "JDBC_EXECUTE", ex.jdbcMethod(), null, ex.outcome(),
                        ex.error() == null ? null : ex.error().exceptionClass(),
                        ex.error() == null ? null : ex.error().sqlState(),
                        ex.error() == null ? null : ex.error().vendorCode(),
                        ex.startOffsetNanos(), ex.endOffsetNanos(), ex.durationNanos()));
                case JdbcCommitEvent c -> addOp(allOps, opsByLease, new JdbcOperationRecord(
                        c.eventId(), c.leaseId(), c.requestId(), c.transactionId(),
                        null, null, null,
                        "JDBC_COMMIT", c.jdbcMethod(), null, c.outcome(),
                        c.error() == null ? null : c.error().exceptionClass(),
                        c.error() == null ? null : c.error().sqlState(),
                        c.error() == null ? null : c.error().vendorCode(),
                        c.startOffsetNanos(), c.endOffsetNanos(), c.durationNanos()));
                case JdbcRollbackEvent r -> addOp(allOps, opsByLease, new JdbcOperationRecord(
                        r.eventId(), r.leaseId(), r.requestId(), r.transactionId(),
                        null, null, null,
                        "JDBC_ROLLBACK", r.jdbcMethod(), r.rollbackScope(), r.outcome(),
                        r.error() == null ? null : r.error().exceptionClass(),
                        r.error() == null ? null : r.error().sqlState(),
                        r.error() == null ? null : r.error().vendorCode(),
                        r.startOffsetNanos(), r.endOffsetNanos(), r.durationNanos()));
                case JdbcOtherEvent o -> addOp(allOps, opsByLease, new JdbcOperationRecord(
                        o.eventId(), o.leaseId(), o.requestId(), o.transactionId(),
                        null, null, null,
                        "JDBC_OTHER", o.jdbcMethod(), null, o.outcome(),
                        o.error() == null ? null : o.error().exceptionClass(),
                        o.error() == null ? null : o.error().sqlState(),
                        o.error() == null ? null : o.error().vendorCode(),
                        o.startOffsetNanos(), o.endOffsetNanos(), o.durationNanos()));
                case LeaseReleaseEvent rel -> addOp(allOps, opsByLease, new JdbcOperationRecord(
                        rel.eventId(), rel.leaseId(), rel.requestId(), rel.transactionId(),
                        null, null, null,
                        "LEASE_RELEASE", rel.jdbcMethod(), null, rel.outcome(),
                        rel.error() == null ? null : rel.error().exceptionClass(),
                        rel.error() == null ? null : rel.error().sqlState(),
                        rel.error() == null ? null : rel.error().vendorCode(),
                        rel.startOffsetNanos(), rel.endOffsetNanos(), rel.durationNanos()));
                case LockPollSampleEvent p -> pollEvents.add(p);
                case LockWaitObservedEvent w -> lockEvents.add(w);
            }
        }

        String captureId = start != null ? start.captureId()
                : (end != null ? end.captureId() : (events.isEmpty() ? "unknown" : events.getFirst().captureId()));
        long captureDuration = end != null ? Math.max(maxOffset, end.endOffsetNanos()) : maxOffset;
        boolean complete = end != null && "COMPLETE".equals(end.status());
        List<String> warnings = new ArrayList<>();
        if (end == null) {
            warnings.add("MISSING_CAPTURE_END");
        } else {
            if (end.dropped() > 0) {
                warnings.add("EVENTS_DROPPED:" + end.dropped());
            }
            if (end.openLeases() > 0) {
                warnings.add("OPEN_LEASES_AT_END:" + end.openLeases());
            }
            if (end.writerFailed()) {
                warnings.add("WRITER_FAILED");
            }
            if (end.drainTimedOut()) {
                warnings.add("DRAIN_TIMED_OUT");
            }
        }

        // HTTP Requests
        List<HttpRequestRecord> requests = new ArrayList<>(httpEvents.size());
        Map<Long, HttpRequestRecord> requestById = new HashMap<>();
        for (HttpRequestEvent h : httpEvents) {
            if (h.requestId() == null) {
                continue;
            }
            HttpRequestRecord rec = new HttpRequestRecord(
                    h.requestId(), h.httpMethod(), h.route(), h.httpStatus(), h.outcome(),
                    h.jvmThreadId(), h.startOffsetNanos(), h.endOffsetNanos(), h.durationNanos(),
                    h.error() == null ? null : h.error().exceptionClass());
            requests.add(rec);
            requestById.put(rec.requestId(), rec);
        }
        requests.sort(Comparator.comparingLong(HttpRequestRecord::startOffsetNanos));

        // Transactions
        List<TransactionRecord> transactions = new ArrayList<>();
        Map<Long, Long> txTerminalNanos = new HashMap<>();
        for (Map.Entry<Long, List<TxBoundaryEvent>> entry : txBoundaries.entrySet()) {
            List<TxBoundaryEvent> bs = entry.getValue();
            bs.sort(Comparator.comparingLong(TxBoundaryEvent::startOffsetNanos));
            TxBoundaryEvent first = bs.getFirst();
            TxBoundaryEvent last = bs.getLast();
            String outcome = "OPEN";
            for (TxBoundaryEvent b : bs) {
                switch (b.phase()) {
                    case "AFTER_COMMIT" -> {
                        outcome = "COMMITTED";
                        txTerminalNanos.put(entry.getKey(), b.endOffsetNanos());
                    }
                    case "AFTER_ROLLBACK" -> {
                        outcome = "ROLLED_BACK";
                        txTerminalNanos.put(entry.getKey(), b.endOffsetNanos());
                    }
                    case "AFTER_BEGIN" -> {
                        if ("FAILURE".equals(b.outcome())) {
                            outcome = "BEGIN_FAILED";
                        }
                    }
                    default -> {}
                }
            }
            transactions.add(new TransactionRecord(
                    entry.getKey(), first.requestId(), first.managerType(), outcome, false,
                    first.startOffsetNanos(), last.endOffsetNanos(),
                    Math.max(0L, last.endOffsetNanos() - first.startOffsetNanos())));
        }
        transactions.sort(Comparator.comparingLong(TransactionRecord::startOffsetNanos));

        // Acquire attempts
        acquireEvents.sort(Comparator.comparingLong(LeaseAcquireEvent::startOffsetNanos));
        List<AcquireAttemptRecord> acquireAttempts = new ArrayList<>(acquireEvents.size());
        Map<Long, AcquireAttemptRecord> acquireByLease = new HashMap<>();
        List<Double> acquireWaitsMs = new ArrayList<>();
        long failedAcquires = 0L;
        for (LeaseAcquireEvent a : acquireEvents) {
            AcquireAttemptRecord rec = new AcquireAttemptRecord(
                    a.acquireAttemptId(), a.requestId(), a.transactionId(), a.leaseId(),
                    a.poolName(), a.outcome(),
                    a.error() == null ? null : a.error().exceptionClass(),
                    a.error() == null ? null : a.error().sqlState(),
                    a.error() == null ? null : a.error().vendorCode(),
                    a.startOffsetNanos(), a.endOffsetNanos(), a.durationNanos());
            acquireAttempts.add(rec);
            acquireWaitsMs.add(a.durationNanos() / NANOS_PER_MS);
            if ("FAILURE".equals(a.outcome())) {
                failedAcquires++;
            } else if (a.leaseId() != null) {
                acquireByLease.put(a.leaseId(), rec);
            }
        }

        // Lock poll samples (must precede lease marking so hasLockWait can be populated)
        pollEvents.sort(Comparator.comparingLong(LockPollSampleEvent::startOffsetNanos));
        int configuredPollMs = (start != null && start.lockPollIntervalMs() != null) ? start.lockPollIntervalMs() : 50;
        long pollGapThresholdNanos = Math.max(1L, configuredPollMs) * 2L * 1_000_000L;
        List<LockPollSampleRecord> pollSamples = new ArrayList<>(pollEvents.size());
        Map<Long, LockPollSampleRecord> pollById = new HashMap<>();
        LockPollSampleEvent prevPoll = null;
        for (LockPollSampleEvent p : pollEvents) {
            boolean gapBefore = prevPoll != null && (p.startOffsetNanos() - prevPoll.endOffsetNanos()) >= pollGapThresholdNanos;
            LockPollSampleRecord rec = new LockPollSampleRecord(
                    p.pollId(), p.startOffsetNanos(), p.endOffsetNanos(), p.durationNanos(),
                    p.waitRowCount(), gapBefore, p.outcome());
            pollSamples.add(rec);
            pollById.put(rec.pollId(), rec);
            prevPoll = p;
        }

        // First pass: build raw leases (without lock wait flag yet) and exclusive time slices
        List<ConnectionLeaseRecord> preliminaryLeases = new ArrayList<>();
        List<LeaseTimeSliceRecord> allSlices = new ArrayList<>();
        EnumMap<AttributionCategory, Long> attributionTotals = new EnumMap<>(AttributionCategory.class);
        for (AttributionCategory cat : AttributionCategory.values()) {
            attributionTotals.put(cat, 0L);
        }
        Map<Long, List<ConnectionLeaseRecord>> leasesBySession = new TreeMap<>();
        boolean anyOverlap = false;

        for (LeaseAcquireEvent a : acquireEvents) {
            if (!"SUCCESS".equals(a.outcome()) || a.leaseId() == null) {
                continue;
            }
            long leaseId = a.leaseId();
            List<JdbcOperationRecord> ops = opsByLease.getOrDefault(leaseId, List.of());
            ops = new ArrayList<>(ops);
            ops.sort(Comparator.comparingLong(JdbcOperationRecord::startOffsetNanos));

            JdbcOperationRecord firstSuccessRelease = null;
            boolean hadFailedRelease = false;
            for (JdbcOperationRecord op : ops) {
                if ("LEASE_RELEASE".equals(op.category())) {
                    if ("SUCCESS".equals(op.outcome()) && firstSuccessRelease == null) {
                        firstSuccessRelease = op;
                    } else if ("FAILURE".equals(op.outcome())) {
                        hadFailedRelease = true;
                    }
                }
            }

            long leaseStart = a.endOffsetNanos();
            long leaseEnd;
            String leaseStatus;
            if (firstSuccessRelease != null) {
                leaseEnd = Math.max(leaseStart, firstSuccessRelease.endOffsetNanos());
                leaseStatus = "CLOSED";
            } else {
                leaseEnd = Math.max(leaseStart, captureDuration);
                leaseStatus = hadFailedRelease ? "CLOSE_FAILED" : "OPEN_AT_CAPTURE_END";
            }

            TemporalAttributionEngine.AttributionResult attribution =
                    TemporalAttributionEngine.attribute(leaseId, leaseStart, leaseEnd, ops,
                            complete && "CLOSED".equals(leaseStatus));
            if (attribution.hasOverlappingEvents()) {
                anyOverlap = true;
            }
            allSlices.addAll(attribution.slices());
            for (LeaseTimeSliceRecord slice : attribution.slices()) {
                attributionTotals.merge(slice.attribution(), slice.durationNanos(), Long::sum);
            }

            boolean osivExtended = detectOsivExtended(a.transactionId(), txTerminalNanos, leaseEnd,
                    attribution.slices(), ops);
            String routeTemplate = formatRoute(a.requestId() == null ? null : requestById.get(a.requestId()));

            ConnectionLeaseRecord lease = new ConnectionLeaseRecord(
                    leaseId, a.acquireAttemptId(), a.mysqlConnectionId(),
                    a.mysqlSessionStatus() == null ? "UNAVAILABLE" : a.mysqlSessionStatus(),
                    a.requestId(), a.transactionId(), routeTemplate,
                    leaseStatus, attribution.hasOverlappingEvents(), osivExtended, false,
                    leaseStart, leaseEnd, leaseEnd - leaseStart);
            preliminaryLeases.add(lease);
            if (a.mysqlConnectionId() != null) {
                leasesBySession.computeIfAbsent(a.mysqlConnectionId(), ignored -> new ArrayList<>()).add(lease);
            }
        }
        if (anyOverlap) {
            warnings.add("OVERLAPPING_EVENTS");
        }

        // Correlate lock wait edges to leases by physical session + overlapping poll window
        List<LockWaitEdgeRecord> lockEdges = new ArrayList<>(lockEvents.size());
        Set<Long> contendedLeaseIds = new HashSet<>();
        long edgeSeq = 0L;
        for (LockWaitObservedEvent w : lockEvents) {
            LockPollSampleRecord sample = pollById.get(w.pollId());
            long pollStart = sample != null ? sample.startOffsetNanos() : w.startOffsetNanos();
            long pollEnd = sample != null ? sample.endOffsetNanos() : w.endOffsetNanos();
            MatchResult waiterMatch = matchLease(leasesBySession, w.waiterConnId(), pollStart, pollEnd);
            MatchResult blockerMatch = matchLease(leasesBySession, w.blockerConnId(), pollStart, pollEnd);
            if (waiterMatch.leaseId() != null) {
                contendedLeaseIds.add(waiterMatch.leaseId());
            }
            lockEdges.add(new LockWaitEdgeRecord(
                    ++edgeSeq, w.pollId(), w.waiterConnId(), w.blockerConnId(),
                    w.waiterThreadId(), w.blockerThreadId(), w.waiterTrxId(), w.blockerTrxId(),
                    waiterMatch.leaseId(), blockerMatch.leaseId(),
                    waiterMatch.status(), blockerMatch.status(),
                    w.lockSchema(), w.lockTable(), w.lockIndex(),
                    w.lockType(), w.lockMode(), w.lockStatus()));
        }

        // Finalize leases with hasLockWait flag
        List<ConnectionLeaseRecord> leases = new ArrayList<>(preliminaryLeases.size());
        List<Double> leaseDurationsMs = new ArrayList<>(preliminaryLeases.size());
        long osivCount = 0L;
        long openLeasesAtEnd = 0L;
        Map<Long, ConnectionLeaseRecord> leaseById = new HashMap<>();
        for (ConnectionLeaseRecord l : preliminaryLeases) {
            boolean hasLock = contendedLeaseIds.contains(l.leaseId());
            ConnectionLeaseRecord updated = new ConnectionLeaseRecord(
                    l.leaseId(), l.acquireAttemptId(), l.mysqlConnectionId(), l.mysqlSessionStatus(),
                    l.acquiredRequestId(), l.acquiredTransactionId(), l.routeTemplate(),
                    l.leaseStatus(), l.hasOverlappingEvents(), l.osivExtended(), hasLock,
                    l.startOffsetNanos(), l.endOffsetNanos(), l.durationNanos());
            leases.add(updated);
            leaseById.put(updated.leaseId(), updated);
            leaseDurationsMs.add(updated.durationNanos() / NANOS_PER_MS);
            if (updated.osivExtended()) {
                osivCount++;
            }
            if (!"CLOSED".equals(updated.leaseStatus())) {
                openLeasesAtEnd++;
            }
        }
        leases.sort(Comparator.comparingLong(ConnectionLeaseRecord::startOffsetNanos));

        // Physical sessions with deterministic slotIndex
        List<PhysicalSessionRecord> physicalSessions = new ArrayList<>(leasesBySession.size());
        int slot = 0;
        for (Map.Entry<Long, List<ConnectionLeaseRecord>> entry : leasesBySession.entrySet()) {
            long totalLeaseNanos = 0L;
            for (ConnectionLeaseRecord l : entry.getValue()) {
                totalLeaseNanos += l.durationNanos();
            }
            physicalSessions.add(new PhysicalSessionRecord(entry.getKey(), slot++, entry.getValue().size(), totalLeaseNanos));
        }

        // SQL Hotspots & N+1 detection
        SqlHotspotComputation sqlResult = computeSqlHotspots(allOps, leaseById, threshold);

        // Peak active leases via sweep line
        int peakActive = computePeakActive(leases);

        // Attribution breakdown
        long totalAttributedNanos = 0L;
        for (long v : attributionTotals.values()) {
            totalAttributedNanos += v;
        }
        List<AttributionBreakdown> breakdowns = new ArrayList<>(AttributionCategory.values().length);
        for (AttributionCategory cat : AttributionCategory.values()) {
            long v = attributionTotals.getOrDefault(cat, 0L);
            double ratio = totalAttributedNanos == 0L ? 0.0 : (double) v / totalAttributedNanos;
            breakdowns.add(new AttributionBreakdown(cat, v, ratio));
        }

        // Route summaries
        List<RouteSummary> topRoutes = computeRouteSummaries(requests, leases, acquireByLease, opsByLease);

        CaptureRunRecord run = new CaptureRunRecord(
                captureId,
                start == null ? "capture" : start.label(),
                start == null ? List.of() : start.tags(),
                start != null ? start.schemaVersion() : (end != null ? end.schemaVersion() : 2),
                start == null || start.utcAnchor() == null ? "" : start.utcAnchor(),
                captureDuration,
                end != null ? "COMPLETED" : "CAPTURING",
                complete ? "COMPLETE" : "INCOMPLETE",
                end != null ? end.observed() : events.size(),
                end != null ? end.written() : events.size(),
                end != null ? end.dropped() : 0L,
                end != null ? end.openLeases() : openLeasesAtEnd,
                end != null && end.writerFailed(),
                end != null && end.drainTimedOut(),
                start == null || start.sqlFingerprintMode() == null ? "OFF" : start.sqlFingerprintMode(),
                start == null ? null : start.lockPollIntervalMs(),
                start == null ? null : start.poolName(),
                start == null ? null : start.maxPoolSize(),
                null
        );

        CaptureOverview overview = new CaptureOverview(
                run.captureId(), run.label(), run.status(), run.completeness(), List.copyOf(warnings),
                run.poolName(), run.maxPoolSize(), peakActive, physicalSessions.size(),
                requests.size(), acquireAttempts.size(), failedAcquires, leases.size(), openLeasesAtEnd,
                percentiles(acquireWaitsMs), percentiles(leaseDurationsMs),
                lockEdges.size(), sqlResult.nPlusOneSuspectedLeases(), osivCount,
                List.copyOf(breakdowns), topRoutes
        );

        allOps.sort(Comparator.comparingLong(JdbcOperationRecord::startOffsetNanos));
        return new AnalyzedCapture(
                run, List.copyOf(requests), List.copyOf(transactions), List.copyOf(physicalSessions),
                List.copyOf(acquireAttempts), List.copyOf(leases), List.copyOf(allOps),
                List.copyOf(allSlices), sqlResult.hotspots(), List.copyOf(pollSamples),
                List.copyOf(lockEdges), overview
        );
    }

    private static void addOp(List<JdbcOperationRecord> allOps,
                              Map<Long, List<JdbcOperationRecord>> opsByLease,
                              JdbcOperationRecord op) {
        allOps.add(op);
        opsByLease.computeIfAbsent(op.leaseId(), ignored -> new ArrayList<>()).add(op);
    }

    private static boolean detectOsivExtended(Long acquiredTxId,
                                              Map<Long, Long> txTerminalNanos,
                                              long leaseEnd,
                                              List<LeaseTimeSliceRecord> slices,
                                              List<JdbcOperationRecord> ops) {
        if (acquiredTxId == null) {
            return false;
        }
        Long txEnd = txTerminalNanos.get(acquiredTxId);
        if (txEnd == null || txEnd >= leaseEnd) {
            return false;
        }
        for (JdbcOperationRecord op : ops) {
            if ("JDBC_EXECUTE".equals(op.category()) && op.transactionId() == null && op.startOffsetNanos() >= txEnd) {
                return true;
            }
        }
        for (LeaseTimeSliceRecord slice : slices) {
            if (slice.attribution() == AttributionCategory.NON_JDBC_RESIDUAL
                    && slice.endOffsetNanos() > txEnd
                    && slice.durationNanos() > 0L) {
                return true;
            }
        }
        return false;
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

    private static SqlHotspotComputation computeSqlHotspots(List<JdbcOperationRecord> allOps,
                                                            Map<Long, ConnectionLeaseRecord> leaseById,
                                                            int threshold) {
        Map<String, SqlAccum> accums = new LinkedHashMap<>();
        Set<Long> nPlusOneLeasesGlobal = new HashSet<>();

        for (JdbcOperationRecord op : allOps) {
            if (!"JDBC_EXECUTE".equals(op.category()) || op.sqlFingerprint() == null) {
                continue;
            }
            SqlAccum acc = accums.computeIfAbsent(op.sqlFingerprint(),
                    fp -> new SqlAccum(fp, op.sqlTemplate(), op.sqlKind() == null ? "OTHER" : op.sqlKind()));
            if (acc.template == null && op.sqlTemplate() != null) {
                acc.template = op.sqlTemplate();
            }
            acc.count++;
            acc.totalNanos += op.durationNanos();
            acc.durationsNanos.add(op.durationNanos());
            acc.perLeaseCounts.merge(op.leaseId(), 1, Integer::sum);
            ConnectionLeaseRecord lease = leaseById.get(op.leaseId());
            if (lease != null && lease.routeTemplate() != null) {
                acc.routes.add(lease.routeTemplate());
            }
        }

        List<SqlHotspotRecord> hotspots = new ArrayList<>(accums.size());
        for (SqlAccum acc : accums.values()) {
            int maxRepeat = 0;
            int suspectedCount = 0;
            List<Long> sampleLeases = new ArrayList<>();
            for (Map.Entry<Long, Integer> entry : acc.perLeaseCounts.entrySet()) {
                int repeat = entry.getValue();
                if (repeat > maxRepeat) {
                    maxRepeat = repeat;
                }
                if (repeat >= threshold) {
                    suspectedCount++;
                    nPlusOneLeasesGlobal.add(entry.getKey());
                    if (sampleLeases.size() < 10) {
                        sampleLeases.add(entry.getKey());
                    }
                }
            }
            if (sampleLeases.isEmpty()) {
                for (Long leaseId : acc.perLeaseCounts.keySet()) {
                    sampleLeases.add(leaseId);
                    if (sampleLeases.size() >= 10) {
                        break;
                    }
                }
            }
            acc.durationsNanos.sort(Long::compareTo);
            long p95 = percentileLong(acc.durationsNanos, 0.95);
            double avg = acc.count == 0 ? 0.0 : (double) acc.totalNanos / acc.count;
            hotspots.add(new SqlHotspotRecord(
                    acc.fingerprint, acc.template, acc.kind,
                    acc.count, acc.totalNanos, avg, p95,
                    maxRepeat, suspectedCount,
                    List.copyOf(acc.routes), List.copyOf(sampleLeases)));
        }
        hotspots.sort(Comparator.comparingLong(SqlHotspotRecord::totalDurationNanos).reversed());
        return new SqlHotspotComputation(List.copyOf(hotspots), nPlusOneLeasesGlobal.size());
    }

    private static List<RouteSummary> computeRouteSummaries(List<HttpRequestRecord> requests,
                                                            List<ConnectionLeaseRecord> leases,
                                                            Map<Long, AcquireAttemptRecord> acquireByLease,
                                                            Map<Long, List<JdbcOperationRecord>> opsByLease) {
        Map<String, RouteAccum> byRoute = new LinkedHashMap<>();
        for (HttpRequestRecord req : requests) {
            if (req.routeTemplate() == null) {
                continue;
            }
            String key = req.httpMethod() + " " + req.routeTemplate();
            RouteAccum acc = byRoute.computeIfAbsent(key, ignored -> new RouteAccum(req.httpMethod(), req.routeTemplate()));
            acc.requestCount++;
        }
        for (ConnectionLeaseRecord lease : leases) {
            if (lease.routeTemplate() == null) {
                continue;
            }
            RouteAccum acc = byRoute.get(lease.routeTemplate());
            if (acc == null) {
                String[] parts = lease.routeTemplate().split(" ", 2);
                String method = parts.length == 2 ? parts[0] : "OTHER";
                String route = parts.length == 2 ? parts[1] : lease.routeTemplate();
                acc = byRoute.computeIfAbsent(lease.routeTemplate(), ignored -> new RouteAccum(method, route));
            }
            acc.leaseCount++;
            acc.leaseDurationsMs.add(lease.durationNanos() / NANOS_PER_MS);
            AcquireAttemptRecord acquire = acquireByLease.get(lease.leaseId());
            if (acquire != null) {
                acc.acquireWaitsMs.add(acquire.waitDurationNanos() / NANOS_PER_MS);
            }
            long sqlCount = 0L;
            for (JdbcOperationRecord op : opsByLease.getOrDefault(lease.leaseId(), List.of())) {
                if ("JDBC_EXECUTE".equals(op.category())) {
                    sqlCount++;
                }
            }
            acc.sqlCount += sqlCount;
        }
        List<RouteSummary> summaries = new ArrayList<>(byRoute.size());
        for (RouteAccum acc : byRoute.values()) {
            double avgLeases = acc.requestCount == 0 ? 0.0 : (double) acc.leaseCount / acc.requestCount;
            double avgSql = acc.leaseCount == 0 ? 0.0 : (double) acc.sqlCount / acc.leaseCount;
            summaries.add(new RouteSummary(
                    acc.method, acc.route, acc.requestCount,
                    round2(avgLeases),
                    percentiles(acc.acquireWaitsMs).p95(),
                    percentiles(acc.leaseDurationsMs).p95(),
                    round2(avgSql)));
        }
        summaries.sort(Comparator.comparingDouble(RouteSummary::p95LeaseDurationMs).reversed());
        return List.copyOf(summaries);
    }

    private static int computePeakActive(List<ConnectionLeaseRecord> leases) {
        if (leases.isEmpty()) {
            return 0;
        }
        List<long[]> points = new ArrayList<>(leases.size() * 2);
        for (ConnectionLeaseRecord l : leases) {
            points.add(new long[]{l.startOffsetNanos(), 1});
            points.add(new long[]{l.endOffsetNanos(), -1});
        }
        // End (-1) before start (+1) at identical timestamps for half-open [start, end) intervals
        points.sort((a, b) -> {
            int cmp = Long.compare(a[0], b[0]);
            return cmp != 0 ? cmp : Long.compare(a[1], b[1]);
        });
        int active = 0;
        int peak = 0;
        for (long[] p : points) {
            active += (int) p[1];
            if (active > peak) {
                peak = active;
            }
        }
        return peak;
    }

    public static PercentileStats percentiles(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return PercentileStats.ZERO;
        }
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compareTo);
        return new PercentileStats(
                round2(percentileDouble(sorted, 0.50)),
                round2(percentileDouble(sorted, 0.95)),
                round2(percentileDouble(sorted, 0.99)),
                round2(sorted.getLast())
        );
    }

    private static double percentileDouble(List<Double> sorted, double q) {
        if (sorted.isEmpty()) {
            return 0.0;
        }
        int idx = (int) Math.ceil(q * sorted.size()) - 1;
        idx = Math.max(0, Math.min(sorted.size() - 1, idx));
        return sorted.get(idx);
    }

    private static long percentileLong(List<Long> sorted, double q) {
        if (sorted.isEmpty()) {
            return 0L;
        }
        int idx = (int) Math.ceil(q * sorted.size()) - 1;
        idx = Math.max(0, Math.min(sorted.size() - 1, idx));
        return sorted.get(idx);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String formatRoute(HttpRequestRecord req) {
        return (req == null || req.routeTemplate() == null) ? null : req.httpMethod() + " " + req.routeTemplate();
    }

    private record MatchResult(Long leaseId, String status) {}

    private record SqlHotspotComputation(List<SqlHotspotRecord> hotspots, long nPlusOneSuspectedLeases) {}

    private static final class SqlAccum {
        final String fingerprint;
        final String kind;
        String template;
        long count;
        long totalNanos;
        final List<Long> durationsNanos = new ArrayList<>();
        final Map<Long, Integer> perLeaseCounts = new LinkedHashMap<>();
        final Set<String> routes = new LinkedHashSet<>();

        SqlAccum(String fingerprint, String template, String kind) {
            this.fingerprint = fingerprint;
            this.template = template;
            this.kind = kind;
        }
    }

    private static final class RouteAccum {
        final String method;
        final String route;
        long requestCount;
        long leaseCount;
        long sqlCount;
        final List<Double> acquireWaitsMs = new ArrayList<>();
        final List<Double> leaseDurationsMs = new ArrayList<>();

        RouteAccum(String method, String route) {
            this.method = method;
            this.route = route;
        }
    }
}
