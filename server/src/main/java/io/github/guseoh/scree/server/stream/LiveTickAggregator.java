package io.github.guseoh.scree.server.stream;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.ConnectionUsageAnalyzer;
import io.github.guseoh.scree.analyzer.JdbcOperationMapper;
import io.github.guseoh.scree.analyzer.OsivDetector;
import io.github.guseoh.scree.analyzer.TemporalAttributionEngine;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.ExternalIoEvent;
import io.github.guseoh.scree.core.event.HttpRequestEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.LeaseAcquireEvent;
import io.github.guseoh.scree.core.event.LeaseReleaseEvent;
import io.github.guseoh.scree.core.event.LockPollSampleEvent;
import io.github.guseoh.scree.core.event.LockWaitObservedEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.event.TxBoundaryEvent;
import io.github.guseoh.scree.server.store.StoreModels.PollGapView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineSliceView;
import io.github.guseoh.scree.server.stream.LiveModels.CaptureCompletedMessage;
import io.github.guseoh.scree.server.stream.LiveModels.CaptureCompletedSummary;
import io.github.guseoh.scree.server.stream.LiveModels.LiveAlertMessage;
import io.github.guseoh.scree.server.stream.LiveModels.LiveFailedAcquireItem;
import io.github.guseoh.scree.server.stream.LiveModels.LiveKpis;
import io.github.guseoh.scree.server.stream.LiveModels.LiveLeaseItem;
import io.github.guseoh.scree.server.stream.LiveModels.LiveLockEdgeItem;
import io.github.guseoh.scree.server.stream.LiveModels.LiveSnapshotMessage;
import io.github.guseoh.scree.server.stream.LiveModels.LiveTickMessage;
import io.github.guseoh.scree.server.stream.LiveModels.LiveWindowNanos;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Stage-2 batching aggregator converting raw tailed ScreeEvent batches into 250-500ms LIVE_TICK
 * payloads, ALERT notifications, SNAPSHOT sliding windows, and CAPTURE_COMPLETED/FAILED frames.
 * Reuses JdbcOperationMapper, TemporalAttributionEngine, and OsivDetector so live and offline match.
 */
public final class LiveTickAggregator implements AutoCloseable {
    public static final Duration DEFAULT_TICK_INTERVAL = Duration.ofMillis(300);
    private static final int MAX_RECENT_LEASES = 1_000;
    private static final int MAX_RECENT_FAILED = 300;
    private static final int MAX_RECENT_GAPS = 200;
    private static final int MAX_RECENT_SAMPLES = 500;
    private static final int MAX_BOUNDED_INDEX = 5_000;
    private static final int LOCK_SPIKE_THRESHOLD = 5;
    private static final double NANOS_PER_MS = 1_000_000.0;

    private final String captureId;
    private final LiveStreamHub hub;
    private final ScheduledExecutorService scheduler;
    private final ScheduledFuture<?> tickTask;
    private final Object stateLock = new Object();

    private String status = "CAPTURING";
    private String completeness = "INCOMPLETE";
    private String label;
    private String poolName;
    private Integer maxPoolSize;
    private Integer lockPollIntervalMs;
    private long wallStartMs = System.currentTimeMillis();
    private long lastOffsetNanos;
    private long windowStartNanos;
    private long observedEvents;
    private long droppedEvents;
    private long lastAlertedDropped;
    private long seq;
    private long lastEmitWallMs;
    private long lastPollEndNanos = -1L;
    private long lastErrorLogWallMs;
    private boolean completed;

    private final Map<Long, OpenLease> openLeases = new LinkedHashMap<>();
    private final Map<Long, String> routeByRequest = boundedLruMap(MAX_BOUNDED_INDEX);
    private final Map<Long, Long> txEndByTxId = boundedLruMap(MAX_BOUNDED_INDEX);
    private final Map<Long, Long> requestIdByLease = boundedLruMap(MAX_RECENT_LEASES * 2);
    private final Map<Long, Map<String, RepeatCount>> repeatsByRequest = boundedLruMap(MAX_BOUNDED_INDEX);
    private final Map<Long, RequestUse> useByRequest = boundedLruMap(MAX_BOUNDED_INDEX);
    /** Each usage pattern is alerted once per route; the overview reports the totals. */
    private final Set<String> alertedUsage = new HashSet<>();
    private final Deque<LiveLeaseItem> recentLeases = new ArrayDeque<>(MAX_RECENT_LEASES);
    private final Deque<LiveFailedAcquireItem> recentFailedAcquires = new ArrayDeque<>(MAX_RECENT_FAILED);
    private final Deque<PollGapView> recentPollGaps = new ArrayDeque<>(MAX_RECENT_GAPS);
    private final Deque<Double> recentAcquireWaitsMs = new ArrayDeque<>(MAX_RECENT_SAMPLES);
    private final Deque<Double> recentLeaseDurationsMs = new ArrayDeque<>(MAX_RECENT_SAMPLES);

    private List<LiveLeaseItem> pendingNewLeases = new ArrayList<>();
    private List<LiveFailedAcquireItem> pendingFailedAcquires = new ArrayList<>();
    private List<LiveLockEdgeItem> pendingLockEdges = new ArrayList<>();
    private List<PollGapView> pendingPollGaps = new ArrayList<>();
    private List<PendingAlert> pendingAlerts = new ArrayList<>();
    private int pendingFailedDelta;
    private int pendingLockWaitsDelta;
    private boolean dirty;

    public LiveTickAggregator(String captureId, LiveStreamHub hub) {
        this(captureId, hub, DEFAULT_TICK_INTERVAL);
    }

    public LiveTickAggregator(String captureId, LiveStreamHub hub, Duration tickInterval) {
        this.captureId = Objects.requireNonNull(captureId, "captureId");
        this.hub = Objects.requireNonNull(hub, "hub");
        Duration interval = Objects.requireNonNull(tickInterval, "tickInterval");
        this.label = captureId;
        this.hub.registerSnapshotProvider(captureId, this::snapshot);
        long periodMs = Math.max(25L, interval.toMillis());
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r ->
                Thread.ofPlatform().daemon().name("scree-tick-" + captureId).unstarted(r));
        this.tickTask = scheduler.scheduleAtFixedRate(this::flushTickQuietly, periodMs, periodMs, TimeUnit.MILLISECONDS);
    }

    public void onBatch(List<ScreeEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        synchronized (stateLock) {
            for (ScreeEvent event : events) {
                processEventLocked(event);
            }
        }
    }

    public void onComplete(AnalyzedCapture analyzed) {
        TickBroadcast pendingBroadcast;
        CaptureCompletedMessage doneMsg;
        synchronized (stateLock) {
            if (completed) {
                return;
            }
            completed = true;
            pendingBroadcast = prepareTickLocked(true);
            status = analyzed.run().status();
            completeness = analyzed.run().completeness();
            observedEvents = analyzed.run().observedEvents();
            droppedEvents = analyzed.run().droppedEvents();
            long doneSeq = ++seq;
            CaptureCompletedSummary summary = new CaptureCompletedSummary(
                    analyzed.run().observedEvents(),
                    analyzed.run().writtenEvents(),
                    analyzed.run().droppedEvents(),
                    analyzed.run().openLeases());
            boolean failed = analyzed.run().writerFailed() || analyzed.run().drainTimedOut() || "FAILED".equals(status);
            doneMsg = failed
                    ? CaptureCompletedMessage.failed(captureId, doneSeq, completeness, summary)
                    : CaptureCompletedMessage.completed(captureId, doneSeq, completeness, summary);
        }
        tickTask.cancel(false);
        broadcastBatch(pendingBroadcast);
        hub.broadcastObject(captureId, doneMsg.type(), doneMsg);
        hub.unregisterSnapshotProvider(captureId);
        scheduler.shutdown();
    }

    public LiveSnapshotMessage snapshot() {
        synchronized (stateLock) {
            LiveKpis kpis = buildKpisLocked(0, 0);
            return LiveSnapshotMessage.of(
                    captureId, seq, status, completeness, label, poolName, maxPoolSize, kpis,
                    List.copyOf(recentLeases), List.copyOf(recentFailedAcquires), List.copyOf(recentPollGaps));
        }
    }

    /** Explicitly flushes any queued delta tick (useful for deterministic unit tests). */
    public void flushNow() {
        flushTickQuietly();
    }

    private void processEventLocked(ScreeEvent event) {
        if (event.endOffsetNanos() > lastOffsetNanos) {
            lastOffsetNanos = event.endOffsetNanos();
        }
        switch (event) {
            case CaptureStartEvent start -> {
                label = start.label();
                poolName = start.poolName();
                maxPoolSize = start.maxPoolSize();
                lockPollIntervalMs = start.lockPollIntervalMs();
                wallStartMs = System.currentTimeMillis();
                dirty = true;
            }
            case HttpRequestEvent http -> {
                observedEvents++;
                if (http.requestId() != null && http.route() != null) {
                    String route = http.httpMethod() + " " + http.route();
                    routeByRequest.put(http.requestId(), route);
                    backfillRouteLocked(http.requestId(), route);
                }
                if (http.requestId() != null) {
                    alertRequestRepeatsLocked(http.requestId(), http.endOffsetNanos());
                    alertConnectionUsageLocked(http.requestId(), http.endOffsetNanos());
                }
                dirty = true;
            }
            case TxBoundaryEvent tx -> {
                observedEvents++;
                if (tx.transactionId() != null && ("AFTER_COMMIT".equals(tx.phase()) || "AFTER_ROLLBACK".equals(tx.phase()))) {
                    txEndByTxId.put(tx.transactionId(), tx.endOffsetNanos());
                }
            }
            case LeaseAcquireEvent acq -> {
                observedEvents++;
                double waitMs = round2(acq.durationNanos() / NANOS_PER_MS);
                pushBounded(recentAcquireWaitsMs, waitMs, MAX_RECENT_SAMPLES);
                if ("SUCCESS".equals(acq.outcome()) && acq.leaseId() != null) {
                    long connId = acq.mysqlConnectionId() != null ? acq.mysqlConnectionId() : -1L;
                    openLeases.put(acq.leaseId(), new OpenLease(
                            acq.leaseId(), connId, acq.startOffsetNanos(), acq.endOffsetNanos(),
                            acq.requestId(), acq.transactionId(), acq.jvmThreadId(), acq.poolName()));
                    if (acq.requestId() != null) {
                        useByRequest.computeIfAbsent(acq.requestId(), ignored -> new RequestUse())
                                .acquired(acq.poolName());
                        requestIdByLease.put(acq.leaseId(), acq.requestId());
                    }
                } else if ("FAILURE".equals(acq.outcome())) {
                    String route = acq.requestId() == null ? null : routeByRequest.get(acq.requestId());
                    LiveFailedAcquireItem item = new LiveFailedAcquireItem(
                            acq.acquireAttemptId(), acq.requestId(), route,
                            acq.startOffsetNanos(), acq.endOffsetNanos(),
                            acq.error() == null ? null : acq.error().exceptionClass());
                    pendingFailedAcquires.add(item);
                    pushBounded(recentFailedAcquires, item, MAX_RECENT_FAILED);
                    pendingFailedDelta++;
                }
                dirty = true;
            }
            case JdbcExecuteEvent ex -> {
                observedEvents++;
                OpenLease lease = openLeases.get(ex.leaseId());
                if (lease != null) {
                    lease.addOp(JdbcOperationMapper.fromEvent(ex));
                    if ("SELECT".equals(ex.sqlKind()) && ex.sqlFingerprint() != null) {
                        int leaseRepeat = lease.fpCounts.merge(ex.sqlFingerprint(), 1, Integer::sum);
                        Long requestId = ex.requestId() != null ? ex.requestId() : lease.requestId;
                        if (requestId != null) {
                            repeatsByRequest.computeIfAbsent(requestId, ignored -> new HashMap<>())
                                    .computeIfAbsent(ex.sqlFingerprint(), ignored -> new RepeatCount())
                                    .add(leaseRepeat);
                        }
                    }
                }
            }
            case ExternalIoEvent io -> {
                observedEvents++;
                boolean insideLease = false;
                for (OpenLease lease : openLeases.values()) {
                    boolean sameCtx = (lease.requestId != null && lease.requestId.equals(io.requestId()))
                            || (lease.requestId == null && io.requestId() == null && lease.jvmThreadId == io.jvmThreadId());
                    if (sameCtx && io.endOffsetNanos() > lease.startOffsetNanos) {
                        insideLease = true;
                        String host = io.targetHost() == null ? "" : io.targetHost();
                        String path = io.targetPath() == null ? "" : io.targetPath();
                        String target = (io.httpMethod() == null ? "" : io.httpMethod() + " ") + host + path
                                + (io.httpStatus() != null ? " [" + io.httpStatus() + "]" : "");
                        lease.addOp(new JdbcOperationRecord(
                                io.eventId(), lease.leaseId, io.requestId(), io.transactionId(),
                                null, target.trim(), io.ioType(), "EXTERNAL_IO",
                                (io.ioType() == null ? "HTTP" : io.ioType()) + " " + io.httpMethod(),
                                null, io.outcome(), io.error() == null ? null : io.error().exceptionClass(),
                                null, null, io.startOffsetNanos(), io.endOffsetNanos(), io.durationNanos()));
                    }
                }
                if (insideLease && io.transactionId() != null && io.requestId() != null) {
                    RequestUse use = useByRequest.computeIfAbsent(io.requestId(), ignored -> new RequestUse());
                    use.externalCallsInTx++;
                    use.externalHost = io.targetHost();
                }
            }
            case LeaseReleaseEvent rel -> {
                observedEvents++;
                OpenLease lease = openLeases.get(rel.leaseId());
                if (lease != null) {
                    lease.addOp(JdbcOperationMapper.fromEvent(rel));
                    if ("SUCCESS".equals(rel.outcome())) {
                        openLeases.remove(rel.leaseId());
                        RequestUse use = lease.requestId == null ? null : useByRequest.get(lease.requestId);
                        if (use != null) {
                            use.released(lease.poolName);
                        }
                        completeLeaseLocked(lease, rel);
                    }
                }
                dirty = true;
            }
            case LockPollSampleEvent poll -> {
                observedEvents++;
                long gapThreshold = Math.max(1L, lockPollIntervalMs == null ? 50 : lockPollIntervalMs) * 2L * 1_000_000L;
                if (lastPollEndNanos >= 0L && (poll.startOffsetNanos() - lastPollEndNanos) >= gapThreshold) {
                    PollGapView gap = new PollGapView(lastPollEndNanos, poll.startOffsetNanos());
                    pendingPollGaps.add(gap);
                    pushBounded(recentPollGaps, gap, MAX_RECENT_GAPS);
                    dirty = true;
                }
                lastPollEndNanos = Math.max(lastPollEndNanos, poll.endOffsetNanos());
            }
            case LockWaitObservedEvent w -> {
                observedEvents++;
                if (w.waiterConnId() > 0) {
                    for (OpenLease lease : openLeases.values()) {
                        if (lease.mysqlConnectionId == w.waiterConnId()) {
                            lease.hasLockWait = true;
                        }
                    }
                }
                pendingLockEdges.add(new LiveLockEdgeItem(
                        w.pollId(), w.waiterConnId(), w.blockerConnId(), w.lockTable(), w.lockMode()));
                pendingLockWaitsDelta++;
                dirty = true;
            }
            case CaptureEndEvent end -> {
                observedEvents = Math.max(observedEvents, end.observed());
                droppedEvents = Math.max(droppedEvents, end.dropped());
                completeness = end.status();
                if (droppedEvents > lastAlertedDropped) {
                    pendingAlerts.add(new PendingAlert(
                            "WARN", "EVENT_DROPPED",
                            "Target capture queue dropped " + droppedEvents + " events. Completeness will be marked INCOMPLETE.",
                            end.endOffsetNanos()));
                    lastAlertedDropped = droppedEvents;
                }
                if (end.observationFailures() > 0) {
                    pendingAlerts.add(new PendingAlert(
                            "WARN", "OBSERVATION_FAILED",
                            "Scree lost " + end.observationFailures() + " observations because its own measurement failed. "
                                    + "The application was not affected.",
                            end.endOffsetNanos()));
                }
                dirty = true;
            }
            default -> {
                JdbcOperationRecord op = JdbcOperationMapper.fromEvent(event);
                if (op != null) {
                    observedEvents++;
                    OpenLease lease = openLeases.get(op.leaseId());
                    if (lease != null) {
                        lease.addOp(op);
                    }
                }
            }
        }
    }

    /** Repeats spread over many leases of one request never reach the per-lease threshold, so check them at request end. */
    private void alertRequestRepeatsLocked(long requestId, long endNanos) {
        Map<String, RepeatCount> repeats = repeatsByRequest.remove(requestId);
        if (repeats == null) {
            return;
        }
        for (Map.Entry<String, RepeatCount> entry : repeats.entrySet()) {
            RepeatCount count = entry.getValue();
            if (count.total >= CaptureAnalyzer.DEFAULT_N_PLUS_ONE_THRESHOLD
                    && count.maxPerLease < CaptureAnalyzer.DEFAULT_N_PLUS_ONE_THRESHOLD) {
                pendingAlerts.add(new PendingAlert(
                        "INFO", "N_PLUS_ONE_DETECTED",
                        "Request #" + requestId + " repeated SQL fingerprint " + entry.getKey()
                                + " " + count.total + " times across several leases.",
                        endNanos));
            }
        }
    }

    private void alertConnectionUsageLocked(long requestId, long endNanos) {
        RequestUse use = useByRequest.remove(requestId);
        if (use == null) {
            return;
        }
        String route = routeByRequest.getOrDefault(requestId, "Request #" + requestId);
        if (use.maxHeld >= ConnectionUsageAnalyzer.CONCURRENT_LEASE_THRESHOLD) {
            alertUsageOnceLocked("WARN", ConnectionUsageAnalyzer.CONCURRENT_LEASES, route,
                    " held " + use.maxHeld + " connections of one pool at the same time.", endNanos);
        }
        if (use.externalCallsInTx > 0) {
            alertUsageOnceLocked("WARN", ConnectionUsageAnalyzer.EXTERNAL_IO_IN_TX, route,
                    " called " + use.externalHost + " inside a transaction while holding a connection.", endNanos);
        }
        if (use.acquired >= ConnectionUsageAnalyzer.REPEATED_ACQUIRE_THRESHOLD) {
            alertUsageOnceLocked("INFO", ConnectionUsageAnalyzer.REPEATED_ACQUIRE, route,
                    " borrowed a connection " + use.acquired + " times in one request.", endNanos);
        }
    }

    private void alertUsageOnceLocked(String severity, String code, String route, String message, long atNanos) {
        if (alertedUsage.size() < MAX_BOUNDED_INDEX && alertedUsage.add(code + ' ' + route)) {
            pendingAlerts.add(new PendingAlert(severity, code, route + message, atNanos));
        }
    }

    private void backfillRouteLocked(long requestId, String route) {
        for (int i = 0; i < pendingNewLeases.size(); i++) {
            LiveLeaseItem item = pendingNewLeases.get(i);
            if (item.route() == null && Long.valueOf(requestId).equals(requestIdByLease.get(item.leaseId()))) {
                pendingNewLeases.set(i, withRoute(item, route));
            }
        }
        if (!recentLeases.isEmpty()) {
            List<LiveLeaseItem> copy = new ArrayList<>(recentLeases);
            boolean changed = false;
            for (int i = 0; i < copy.size(); i++) {
                LiveLeaseItem item = copy.get(i);
                if (item.route() == null && Long.valueOf(requestId).equals(requestIdByLease.get(item.leaseId()))) {
                    copy.set(i, withRoute(item, route));
                    changed = true;
                }
            }
            if (changed) {
                recentLeases.clear();
                recentLeases.addAll(copy);
            }
        }
    }

    private static LiveLeaseItem withRoute(LiveLeaseItem item, String route) {
        return new LiveLeaseItem(item.leaseId(), item.mysqlConnectionId(), item.acquireStartNanos(),
                item.startOffsetNanos(), item.endOffsetNanos(), route,
                item.hasLockWait(), item.osivExtended(), item.txEndOffsetNanos(), item.slices(),
                item.postTxIdleHold());
    }

    private void completeLeaseLocked(OpenLease lease, LeaseReleaseEvent rel) {
        long endNanos = Math.max(lease.startOffsetNanos, rel.endOffsetNanos());
        double durMs = round2((endNanos - lease.startOffsetNanos) / NANOS_PER_MS);
        pushBounded(recentLeaseDurationsMs, durMs, MAX_RECENT_SAMPLES);

        var result = TemporalAttributionEngine.attribute(
                lease.leaseId, lease.startOffsetNanos, endNanos, lease.ops, droppedEvents == 0);
        List<TimelineSliceView> slices = new ArrayList<>(result.slices().size());
        for (LeaseTimeSliceRecord s : result.slices()) {
            slices.add(new TimelineSliceView(s.attribution(), s.startOffsetNanos(), s.endOffsetNanos()));
        }

        String route = lease.requestId == null ? null : routeByRequest.get(lease.requestId);
        Long txEnd = OsivDetector.resolveLastTxEndNanos(lease.transactionId, lease.ops, txEndByTxId);
        OsivDetector.PostTxHold postTxHold = OsivDetector.classify(txEnd, result.slices(), lease.ops);

        LiveLeaseItem item = new LiveLeaseItem(
                lease.leaseId, lease.mysqlConnectionId, lease.acquireStartNanos,
                lease.startOffsetNanos, endNanos, route,
                lease.hasLockWait, postTxHold == OsivDetector.PostTxHold.SQL_AFTER_TX, txEnd, List.copyOf(slices),
                postTxHold == OsivDetector.PostTxHold.IDLE);
        pendingNewLeases.add(item);
        pushBounded(recentLeases, item, MAX_RECENT_LEASES);

        for (Map.Entry<String, Integer> entry : lease.fpCounts.entrySet()) {
            if (entry.getValue() >= CaptureAnalyzer.DEFAULT_N_PLUS_ONE_THRESHOLD) {
                pendingAlerts.add(new PendingAlert(
                        "INFO", "N_PLUS_ONE_DETECTED",
                        "Lease #" + lease.leaseId + " repeated SQL fingerprint " + entry.getKey()
                                + " " + entry.getValue() + " times.",
                        endNanos));
            }
        }
    }

    private void flushTickQuietly() {
        try {
            TickBroadcast batch;
            synchronized (stateLock) {
                batch = prepareTickLocked(false);
            }
            // Broadcast outside stateLock so slow serialization or hub contention never blocks onBatch/snapshot.
            broadcastBatch(batch);
        } catch (RuntimeException err) {
            long now = System.currentTimeMillis();
            if (now - lastErrorLogWallMs >= 5_000L) {
                lastErrorLogWallMs = now;
                System.err.println("[scree-tick] Tick flush error for " + captureId + ": " + err.getMessage());
            }
        }
    }

    private TickBroadcast prepareTickLocked(boolean force) {
        if (completed && !force) {
            return null;
        }
        long nowWallMs = System.currentTimeMillis();
        boolean heartbeatDue = (nowWallMs - lastEmitWallMs) >= 1_000L;
        if (!force && !dirty && !heartbeatDue) {
            return null;
        }

        if (pendingLockWaitsDelta >= LOCK_SPIKE_THRESHOLD) {
            pendingAlerts.add(new PendingAlert(
                    "WARN", "LOCK_SPIKE",
                    "Detected " + pendingLockWaitsDelta + " MySQL lock wait observations in the last window.",
                    lastOffsetNanos));
        }

        long tickSeq = ++seq;
        LiveKpis kpis = buildKpisLocked(pendingFailedDelta, pendingLockWaitsDelta);
        LiveWindowNanos window = new LiveWindowNanos(windowStartNanos, lastOffsetNanos);
        LiveTickMessage tick = LiveTickMessage.of(
                captureId, tickSeq, window, kpis,
                List.copyOf(pendingNewLeases),
                List.copyOf(pendingFailedAcquires),
                List.copyOf(pendingLockEdges),
                List.copyOf(pendingPollGaps));

        List<PendingAlert> alertsRaw = deduplicateAlerts(pendingAlerts);
        List<LiveAlertMessage> alertMsgs = new ArrayList<>(alertsRaw.size());
        for (PendingAlert alert : alertsRaw) {
            alertMsgs.add(LiveAlertMessage.of(
                    captureId, ++seq, alert.severity(), alert.code(), alert.message(), alert.atOffsetNanos()));
        }

        pendingNewLeases = new ArrayList<>();
        pendingFailedAcquires = new ArrayList<>();
        pendingLockEdges = new ArrayList<>();
        pendingPollGaps = new ArrayList<>();
        pendingAlerts = new ArrayList<>();
        pendingFailedDelta = 0;
        pendingLockWaitsDelta = 0;
        windowStartNanos = lastOffsetNanos;
        lastEmitWallMs = nowWallMs;
        dirty = false;

        return new TickBroadcast(tick, List.copyOf(alertMsgs));
    }

    private void broadcastBatch(TickBroadcast batch) {
        if (batch == null) {
            return;
        }
        hub.broadcastObject(captureId, "LIVE_TICK", batch.tick());
        for (LiveAlertMessage alertMsg : batch.alerts()) {
            hub.broadcastObject(captureId, "ALERT", alertMsg);
        }
    }

    private List<PendingAlert> deduplicateAlerts(List<PendingAlert> raw) {
        if (raw.size() <= 1) {
            return raw;
        }
        Set<String> seenCodes = new HashSet<>();
        List<PendingAlert> result = new ArrayList<>();
        for (PendingAlert a : raw) {
            if ("N_PLUS_ONE_DETECTED".equals(a.code())) {
                if (seenCodes.add("N_PLUS_ONE_DETECTED")) {
                    result.add(a);
                }
            } else {
                result.add(a);
            }
        }
        return result;
    }

    private LiveKpis buildKpisLocked(int failedDelta, int lockDelta) {
        long elapsedMs = Math.max(0L, System.currentTimeMillis() - wallStartMs);
        double acqP95 = CaptureAnalyzer.percentiles(new ArrayList<>(recentAcquireWaitsMs)).p95();
        double leaseP95 = CaptureAnalyzer.percentiles(new ArrayList<>(recentLeaseDurationsMs)).p95();
        return new LiveKpis(
                elapsedMs, openLeases.size(), maxPoolSize,
                observedEvents, droppedEvents, acqP95, leaseP95,
                failedDelta, lockDelta);
    }

    private static <K, V> Map<K, V> boundedLruMap(int maxEntries) {
        return new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxEntries;
            }
        };
    }

    private static <T> void pushBounded(Deque<T> deque, T item, int cap) {
        while (deque.size() >= cap) {
            deque.pollFirst();
        }
        deque.addLast(item);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    @Override
    public void close() {
        tickTask.cancel(false);
        hub.unregisterSnapshotProvider(captureId);
        scheduler.shutdownNow();
    }

    private record PendingAlert(String severity, String code, String message, long atOffsetNanos) {}

    private record TickBroadcast(LiveTickMessage tick, List<LiveAlertMessage> alerts) {}

    private static final class RepeatCount {
        int total;
        int maxPerLease;

        void add(int leaseRepeat) {
            total++;
            maxPerLease = Math.max(maxPerLease, leaseRepeat);
        }
    }

    private static final class RequestUse {
        final Map<String, Integer> heldByPool = new HashMap<>();
        int acquired;
        int maxHeld;
        int externalCallsInTx;
        String externalHost;

        void acquired(String poolName) {
            acquired++;
            maxHeld = Math.max(maxHeld, heldByPool.merge(poolName == null ? "" : poolName, 1, Integer::sum));
        }

        void released(String poolName) {
            heldByPool.computeIfPresent(poolName, (ignored, held) -> held - 1);
        }
    }

    private static final class OpenLease {
        final long leaseId;
        final long mysqlConnectionId;
        final long acquireStartNanos;
        final long startOffsetNanos;
        final Long requestId;
        final Long transactionId;
        final long jvmThreadId;
        final String poolName;
        final List<JdbcOperationRecord> ops = new ArrayList<>();
        final Map<String, Integer> fpCounts = new HashMap<>();
        boolean hasLockWait;

        OpenLease(long leaseId, long mysqlConnectionId, long acquireStartNanos, long startOffsetNanos,
                  Long requestId, Long transactionId, long jvmThreadId, String poolName) {
            this.leaseId = leaseId;
            this.mysqlConnectionId = mysqlConnectionId;
            this.acquireStartNanos = acquireStartNanos;
            this.startOffsetNanos = startOffsetNanos;
            this.requestId = requestId;
            this.transactionId = transactionId;
            this.jvmThreadId = jvmThreadId;
            this.poolName = poolName == null ? "" : poolName;
        }

        void addOp(JdbcOperationRecord op) {
            ops.add(op);
        }
    }
}
