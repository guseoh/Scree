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
import io.github.guseoh.scree.core.event.ExternalIoEvent;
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

import java.io.BufferedReader;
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
        StreamAccumulator accumulator = newAccumulator(nPlusOneThreshold);
        try (BufferedReader reader = Files.newBufferedReader(eventsJsonl, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    accumulator.accept(JsonlEventParser.parseLine(line));
                }
            }
        }
        return accumulator.finish();
    }

    public static AnalyzedCapture analyze(List<ScreeEvent> events) {
        return analyze(events, DEFAULT_N_PLUS_ONE_THRESHOLD);
    }

    public static AnalyzedCapture analyze(List<ScreeEvent> events, int nPlusOneThreshold) {
        StreamAccumulator accumulator = newAccumulator(nPlusOneThreshold);
        for (ScreeEvent event : events) {
            accumulator.accept(event);
        }
        return accumulator.finish();
    }

    public static StreamAccumulator newAccumulator() {
        return newAccumulator(DEFAULT_N_PLUS_ONE_THRESHOLD);
    }

    public static StreamAccumulator newAccumulator(int nPlusOneThreshold) {
        return new StreamAccumulator(nPlusOneThreshold);
    }

    /**
     * Single-pass streaming accumulator that ingests ScreeEvents incrementally without retaining
     * an intermediate raw List&lt;ScreeEvent&gt;, avoiding redundant file re-reads on capture finalize.
     */
    public static final class StreamAccumulator {
        private final int threshold;
        private CaptureStartEvent start;
        private CaptureEndEvent end;
        private String firstCaptureId;
        private long eventCount;
        private long maxOffset;

        private final List<AnalyzedCapture.Site> sites = new ArrayList<>();
        private final List<HttpRequestEvent> httpEvents = new ArrayList<>();
        private final Map<Long, List<TxBoundaryEvent>> txBoundaries = new HashMap<>();
        private final List<LeaseAcquireEvent> acquireEvents = new ArrayList<>();
        private final Map<Long, List<JdbcOperationRecord>> opsByLease = new HashMap<>();
        private final List<JdbcOperationRecord> allOps = new ArrayList<>();
        private final List<ExternalIoEvent> externalIoEvents = new ArrayList<>();
        private final Map<Long, String> callSiteByLease = new HashMap<>();
        private final List<LockPollSampleEvent> pollEvents = new ArrayList<>();
        private final List<LockWaitObservedEvent> lockEvents = new ArrayList<>();

        StreamAccumulator(int nPlusOneThreshold) {
            this.threshold = Math.max(2, nPlusOneThreshold);
        }

        public void accept(ScreeEvent event) {
            if (event == null) {
                return;
            }
            eventCount++;
            if (firstCaptureId == null && event.captureId() != null) {
                firstCaptureId = event.captureId();
            }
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
                case LeaseAcquireEvent a -> {
                    acquireEvents.add(a);
                    if (a.callSite() != null) sites.add(new AnalyzedCapture.Site("ACQUIRE", a.acquireAttemptId(), a.callSite()));
                }
                case JdbcExecuteEvent ex -> {
                    addOp(allOps, opsByLease, JdbcOperationMapper.fromEvent(ex));
                    if (ex.callSite() != null) sites.add(new AnalyzedCapture.Site("SQL", ex.eventId(), ex.callSite()));
                }
                case JdbcCommitEvent c -> addOp(allOps, opsByLease, JdbcOperationMapper.fromEvent(c));
                case JdbcRollbackEvent r -> addOp(allOps, opsByLease, JdbcOperationMapper.fromEvent(r));
                case JdbcOtherEvent o -> addOp(allOps, opsByLease, JdbcOperationMapper.fromEvent(o));
                case LeaseReleaseEvent rel -> {
                    addOp(allOps, opsByLease, JdbcOperationMapper.fromEvent(rel));
                    if (rel.callSite() != null && !rel.callSite().isBlank()) {
                        callSiteByLease.putIfAbsent(rel.leaseId(), rel.callSite());
                    }
                }
                case ExternalIoEvent io -> externalIoEvents.add(io);
                case LockPollSampleEvent p -> pollEvents.add(p);
                case LockWaitObservedEvent w -> lockEvents.add(w);
            }
        }

        public AnalyzedCapture finish() {
            return buildAnalyzed(this);
        }
    }

    private static AnalyzedCapture buildAnalyzed(StreamAccumulator acc) {
        int threshold = acc.threshold;
        CaptureStartEvent start = acc.start;
        CaptureEndEvent end = acc.end;
        long maxOffset = acc.maxOffset;
        List<HttpRequestEvent> httpEvents = acc.httpEvents;
        Map<Long, List<TxBoundaryEvent>> txBoundaries = acc.txBoundaries;
        List<LeaseAcquireEvent> acquireEvents = acc.acquireEvents;
        Map<Long, List<JdbcOperationRecord>> opsByLease = acc.opsByLease;
        List<JdbcOperationRecord> allOps = new ArrayList<>(acc.allOps);
        List<ExternalIoEvent> externalIoEvents = acc.externalIoEvents;
        Map<Long, String> callSiteByLease = acc.callSiteByLease;
        List<LockPollSampleEvent> pollEvents = acc.pollEvents;
        List<LockWaitObservedEvent> lockEvents = acc.lockEvents;

        String captureId = start != null ? start.captureId()
                : (end != null ? end.captureId() : (acc.firstCaptureId == null ? "unknown" : acc.firstCaptureId));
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
            if (end.observationFailures() > 0) {
                warnings.add("OBSERVATION_FAILED:" + end.observationFailures());
            }
            if (end.sqlAnalysisFailures() > 0) {
                warnings.add("SQL_ANALYSIS_FAILED:" + end.sqlAnalysisFailures());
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
            bs.sort(Comparator.comparingLong(TxBoundaryEvent::startOffsetNanos)
                    .thenComparingLong(TxBoundaryEvent::eventId));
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
        acquireEvents.sort(Comparator.comparingLong(LeaseAcquireEvent::startOffsetNanos)
                .thenComparingLong(LeaseAcquireEvent::eventId));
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

        // Determine configured lock poll interval for gap detection
        int configuredPollMs = (start != null && start.lockPollIntervalMs() != null) ? start.lockPollIntervalMs() : 50;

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
            ops.sort(Comparator.comparingLong(JdbcOperationRecord::startOffsetNanos)
                    .thenComparingLong(JdbcOperationRecord::eventId));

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

            // Correlate observed external I/O (e.g., outbound HTTP calls) that ran inside this lease window.
            for (ExternalIoEvent io : externalIoEvents) {
                boolean sameContext = (a.requestId() != null && a.requestId().equals(io.requestId()))
                        || (a.requestId() == null && io.requestId() == null && a.jvmThreadId() == io.jvmThreadId());
                if (sameContext && io.endOffsetNanos() > leaseStart && io.startOffsetNanos() < leaseEnd) {
                    String target = formatExternalIoTarget(io);
                    JdbcOperationRecord ioOp = new JdbcOperationRecord(
                            io.eventId(), leaseId, io.requestId(), io.transactionId(),
                            null, target, io.ioType(),
                            "EXTERNAL_IO",
                            (io.ioType() == null ? "HTTP" : io.ioType()) + " " + io.httpMethod(),
                            null, io.outcome(),
                            io.error() == null ? null : io.error().exceptionClass(),
                            null, null,
                            io.startOffsetNanos(), io.endOffsetNanos(), io.durationNanos());
                    ops.add(ioOp);
                    allOps.add(ioOp);
                }
            }
            ops.sort(Comparator.comparingLong(JdbcOperationRecord::startOffsetNanos)
                    .thenComparingLong(JdbcOperationRecord::eventId));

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

            Long txEnd = OsivDetector.resolveLastTxEndNanos(a.transactionId(), ops, txTerminalNanos);
            OsivDetector.PostTxHold postTxHold = OsivDetector.classify(txEnd, attribution.slices(), ops);
            String routeTemplate = formatRoute(a.requestId() == null ? null : requestById.get(a.requestId()));

            ConnectionLeaseRecord lease = new ConnectionLeaseRecord(
                    leaseId, a.acquireAttemptId(), a.mysqlConnectionId(),
                    a.mysqlSessionStatus() == null ? "UNAVAILABLE" : a.mysqlSessionStatus(),
                    a.requestId(), a.transactionId(), routeTemplate,
                    leaseStatus, attribution.hasOverlappingEvents(),
                    postTxHold == OsivDetector.PostTxHold.SQL_AFTER_TX, false,
                    leaseStart, leaseEnd, leaseEnd - leaseStart, callSiteByLease.get(leaseId),
                    postTxHold == OsivDetector.PostTxHold.IDLE);
            preliminaryLeases.add(lease);
            if (a.mysqlConnectionId() != null) {
                leasesBySession.computeIfAbsent(a.mysqlConnectionId(), ignored -> new ArrayList<>()).add(lease);
            }
        }
        if (anyOverlap) {
            warnings.add("OVERLAPPING_EVENTS");
        }

        // Correlate lock wait edges to leases by physical session + overlapping poll window
        LockCorrelationEngine.CorrelationResult lockCorrelation =
                LockCorrelationEngine.correlate(pollEvents, lockEvents, leasesBySession, configuredPollMs);
        List<LockPollSampleRecord> pollSamples = lockCorrelation.pollSamples();
        List<LockWaitEdgeRecord> lockEdges = lockCorrelation.lockEdges();
        Set<Long> contendedLeaseIds = lockCorrelation.contendedLeaseIds();

        // Finalize leases with hasLockWait flag
        List<ConnectionLeaseRecord> leases = new ArrayList<>(preliminaryLeases.size());
        List<Double> leaseDurationsMs = new ArrayList<>(preliminaryLeases.size());
        long osivCount = 0L;
        long postTxIdleCount = 0L;
        long openLeasesAtEnd = 0L;
        Map<Long, ConnectionLeaseRecord> leaseById = new HashMap<>();
        for (ConnectionLeaseRecord l : preliminaryLeases) {
            boolean hasLock = contendedLeaseIds.contains(l.leaseId());
            ConnectionLeaseRecord updated = new ConnectionLeaseRecord(
                    l.leaseId(), l.acquireAttemptId(), l.mysqlConnectionId(), l.mysqlSessionStatus(),
                    l.acquiredRequestId(), l.acquiredTransactionId(), l.routeTemplate(),
                    l.leaseStatus(), l.hasOverlappingEvents(), l.osivExtended(), hasLock,
                    l.startOffsetNanos(), l.endOffsetNanos(), l.durationNanos(), l.callSite(),
                    l.postTxIdleHold());
            leases.add(updated);
            leaseById.put(updated.leaseId(), updated);
            leaseDurationsMs.add(updated.durationNanos() / NANOS_PER_MS);
            if (updated.osivExtended()) {
                osivCount++;
            }
            if (updated.postTxIdleHold()) {
                postTxIdleCount++;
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

        // Risky pool usage per request
        List<ConnectionUsageAnalyzer.LeaseUse> leaseUses = new ArrayList<>(leases.size());
        for (ConnectionLeaseRecord l : leases) {
            AcquireAttemptRecord acquired = acquireByLease.get(l.leaseId());
            leaseUses.add(new ConnectionUsageAnalyzer.LeaseUse(l.leaseId(), l.acquiredRequestId(), l.routeTemplate(),
                    acquired == null ? null : acquired.poolName(), l.startOffsetNanos(), l.endOffsetNanos()));
        }
        List<ConnectionUsageAnalyzer.ExternalCall> externalCalls = new ArrayList<>();
        for (JdbcOperationRecord op : allOps) {
            if ("EXTERNAL_IO".equals(op.category())) {
                ConnectionLeaseRecord l = leaseById.get(op.leaseId());
                externalCalls.add(new ConnectionUsageAnalyzer.ExternalCall(op.eventId(), op.leaseId(), op.requestId(),
                        op.transactionId(), l == null ? null : l.routeTemplate(), op.sqlTemplate(), op.durationNanos()));
            }
        }
        ConnectionUsageAnalyzer.Result usage = ConnectionUsageAnalyzer.analyze(leaseUses, externalCalls);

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
        List<RouteSummary> topRoutes = computeRouteSummaries(requests, leases, acquireAttempts, requestById, opsByLease);

        CaptureRunRecord run = new CaptureRunRecord(
                captureId,
                start == null ? "capture" : start.label(),
                start == null ? List.of() : start.tags(),
                start != null ? start.schemaVersion() : (end != null ? end.schemaVersion() : 2),
                start == null || start.utcAnchor() == null ? "" : start.utcAnchor(),
                captureDuration,
                end != null ? "COMPLETED" : "CAPTURING",
                complete ? "COMPLETE" : "INCOMPLETE",
                end != null ? end.observed() : acc.eventCount,
                end != null ? end.written() : acc.eventCount,
                end != null ? end.dropped() : 0L,
                end != null ? end.openLeases() : openLeasesAtEnd,
                end != null && end.writerFailed(),
                end != null && end.drainTimedOut(),
                start == null || start.sqlFingerprintMode() == null ? "OFF" : start.sqlFingerprintMode(),
                start == null ? null : start.lockPollIntervalMs(),
                start == null ? null : start.poolName(),
                start == null ? null : start.maxPoolSize(),
                null,
                end != null ? end.observationFailures() : 0L,
                end != null ? end.sqlAnalysisFailures() : 0L
        );

        CaptureOverview overview = new CaptureOverview(
                run.captureId(), run.label(), run.status(), run.completeness(), List.copyOf(warnings),
                run.poolName(), run.maxPoolSize(), peakActive, physicalSessions.size(),
                requests.size(), acquireAttempts.size(), failedAcquires, leases.size(), openLeasesAtEnd,
                percentiles(acquireWaitsMs), percentiles(leaseDurationsMs),
                lockEdges.size(), sqlResult.nPlusOneSuspectedLeases(), osivCount,
                List.copyOf(breakdowns), topRoutes,
                sqlResult.nPlusOneSuspectedRequests(), postTxIdleCount,
                usage.repeatedAcquireRequests(), usage.concurrentLeaseRequests(), usage.externalIoInTxCalls(),
                usage.warnings()
        );

        allOps.sort(Comparator.comparingLong(JdbcOperationRecord::startOffsetNanos));
        return new AnalyzedCapture(
                run, List.copyOf(requests), List.copyOf(transactions), List.copyOf(physicalSessions),
                List.copyOf(acquireAttempts), List.copyOf(leases), List.copyOf(allOps),
                List.copyOf(allSlices), sqlResult.hotspots(), List.copyOf(pollSamples),
                List.copyOf(lockEdges), List.copyOf(acc.sites), overview
        );
    }

    private static void addOp(List<JdbcOperationRecord> allOps,
                              Map<Long, List<JdbcOperationRecord>> opsByLease,
                              JdbcOperationRecord op) {
        allOps.add(op);
        opsByLease.computeIfAbsent(op.leaseId(), ignored -> new ArrayList<>()).add(op);
    }

    private static SqlHotspotComputation computeSqlHotspots(List<JdbcOperationRecord> allOps,
                                                            Map<Long, ConnectionLeaseRecord> leaseById,
                                                            int threshold) {
        Map<String, SqlAccum> accums = new LinkedHashMap<>();
        Set<Long> nPlusOneLeasesGlobal = new HashSet<>();
        Set<Long> nPlusOneRequestsGlobal = new HashSet<>();

        for (JdbcOperationRecord op : allOps) {
            if (!"JDBC_EXECUTE".equals(op.category()) || op.sqlFingerprint() == null) {
                continue;
            }
            SqlAccum acc = accums.computeIfAbsent(op.sqlFingerprint(),
                    fp -> new SqlAccum(fp, op.sqlTemplate(), op.sqlKind() == null ? "OTHER" : op.sqlKind()));
            // Only the first execution carries the full text of a long template, so keep the longest one seen.
            if (op.sqlTemplate() != null
                    && (acc.template == null || op.sqlTemplate().length() > acc.template.length())) {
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
            Long requestId = op.requestId() != null || lease == null ? op.requestId() : lease.acquiredRequestId();
            if (requestId != null) {
                acc.perRequestLeases.computeIfAbsent(requestId, ignored -> new ArrayList<>()).add(op.leaseId());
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
                if ("SELECT".equals(acc.kind) && repeat >= threshold) {
                    suspectedCount++;
                    nPlusOneLeasesGlobal.add(entry.getKey());
                    if (sampleLeases.size() < 10) {
                        sampleLeases.add(entry.getKey());
                    }
                }
            }
            int maxRequestRepeat = 0;
            int suspectedRequests = 0;
            Set<Long> requestSamples = new LinkedHashSet<>();
            for (Map.Entry<Long, List<Long>> entry : acc.perRequestLeases.entrySet()) {
                int repeat = entry.getValue().size();
                maxRequestRepeat = Math.max(maxRequestRepeat, repeat);
                if ("SELECT".equals(acc.kind) && repeat >= threshold) {
                    suspectedRequests++;
                    nPlusOneRequestsGlobal.add(entry.getKey());
                    requestSamples.addAll(entry.getValue());
                }
            }
            if (sampleLeases.isEmpty()) {
                requestSamples.stream().limit(10).forEach(sampleLeases::add);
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
                    List.copyOf(acc.routes), List.copyOf(sampleLeases),
                    maxRequestRepeat, suspectedRequests));
        }
        hotspots.sort(Comparator.comparingLong(SqlHotspotRecord::totalDurationNanos).reversed());
        return new SqlHotspotComputation(List.copyOf(hotspots), nPlusOneLeasesGlobal.size(), nPlusOneRequestsGlobal.size());
    }

    private static List<RouteSummary> computeRouteSummaries(List<HttpRequestRecord> requests,
                                                            List<ConnectionLeaseRecord> leases,
                                                            List<AcquireAttemptRecord> attempts,
                                                            Map<Long, HttpRequestRecord> requestById,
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
        // Failed attempts have no lease, but still contribute to the request's wait distribution.
        for (AcquireAttemptRecord attempt : attempts) {
            RouteAccum route = byRoute.get(formatRoute(requestById.get(attempt.requestId())));
            if (route != null) {
                route.acquireWaitsMs.add(attempt.waitDurationNanos() / NANOS_PER_MS);
            }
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
            double avgSqlPerRequest = acc.requestCount == 0 ? 0.0 : (double) acc.sqlCount / acc.requestCount;
            summaries.add(new RouteSummary(
                    acc.method, acc.route, acc.requestCount,
                    round2(avgLeases),
                    percentiles(acc.acquireWaitsMs).p95(),
                    percentiles(acc.leaseDurationsMs).p95(),
                    round2(avgSql),
                    round2(avgSqlPerRequest)));
        }
        summaries.sort(Comparator.comparingDouble(RouteSummary::p95LeaseDurationMs).reversed());
        return List.copyOf(summaries);
    }

    private static int computePeakActive(List<ConnectionLeaseRecord> leases) {
        if (leases.isEmpty()) {
            return 0;
        }
        List<long[]> intervals = new ArrayList<>(leases.size());
        for (ConnectionLeaseRecord l : leases) {
            intervals.add(new long[]{l.startOffsetNanos(), l.endOffsetNanos()});
        }
        return computePeakActiveLeases(intervals);
    }

    /** Sweep-line peak concurrency for half-open [start, end) intervals. */
    public static int computePeakActiveLeases(List<long[]> intervals) {
        if (intervals == null || intervals.isEmpty()) {
            return 0;
        }
        List<long[]> points = new ArrayList<>(intervals.size() * 2);
        for (long[] iv : intervals) {
            points.add(new long[]{iv[0], 1});
            points.add(new long[]{iv[1], -1});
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

    private static String formatExternalIoTarget(ExternalIoEvent io) {
        String host = io.targetHost() == null ? "unknown" : io.targetHost();
        String path = io.targetPath() == null ? "/" : io.targetPath();
        String status = io.httpStatus() == null ? "" : " [" + io.httpStatus() + "]";
        return host + path + status;
    }

    private record SqlHotspotComputation(List<SqlHotspotRecord> hotspots, long nPlusOneSuspectedLeases,
                                         long nPlusOneSuspectedRequests) {}

    private static final class SqlAccum {
        final String fingerprint;
        final String kind;
        String template;
        long count;
        long totalNanos;
        final List<Long> durationsNanos = new ArrayList<>();
        final Map<Long, Integer> perLeaseCounts = new LinkedHashMap<>();
        final Map<Long, List<Long>> perRequestLeases = new LinkedHashMap<>();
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
