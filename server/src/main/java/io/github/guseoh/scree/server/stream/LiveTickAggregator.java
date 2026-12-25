package io.github.guseoh.scree.server.stream;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.TemporalAttributionEngine;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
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
 */
public final class LiveTickAggregator implements AutoCloseable {
    public static final Duration DEFAULT_TICK_INTERVAL = Duration.ofMillis(300);
    private static final int MAX_RECENT_LEASES = 1_000;
    private static final int MAX_RECENT_FAILED = 300;
    private static final int MAX_RECENT_GAPS = 200;
    private static final int MAX_RECENT_SAMPLES = 500;
    private static final int N_PLUS_ONE_THRESHOLD = 5;
    private static final int LOCK_SPIKE_THRESHOLD = 5;
    private static final double NANOS_PER_MS = 1_000_000.0;

    private final String captureId;
    private final LiveStreamHub hub;
    private final Duration tickInterval;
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
    private boolean completed;

    private final Map<Long, OpenLease> openLeases = new LinkedHashMap<>();
    private final Map<Long, String> routeByRequest = new HashMap<>();
    private final Map<Long, Long> txEndByTxId = new HashMap<>();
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
        this.tickInterval = Objects.requireNonNull(tickInterval, "tickInterval");
        this.label = captureId;
        this.hub.registerSnapshotProvider(captureId, this::snapshot);
        long periodMs = Math.max(25L, tickInterval.toMillis());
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
        CaptureCompletedMessage doneMsg;
        synchronized (stateLock) {
            if (completed) {
                return;
            }
            completed = true;
            flushTickLocked(true);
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
                    routeByRequest.put(http.requestId(), http.httpMethod() + " " + http.route());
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
                            acq.requestId(), acq.transactionId()));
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
                    lease.addOp(new JdbcOperationRecord(
                            ex.eventId(), ex.leaseId(), ex.requestId(), ex.transactionId(),
                            ex.sqlFingerprint(), ex.sqlTemplate(), ex.sqlKind(),
                            "JDBC_EXECUTE", ex.jdbcMethod(), null, ex.outcome(),
                            ex.error() == null ? null : ex.error().exceptionClass(),
                            ex.error() == null ? null : ex.error().sqlState(),
                            ex.error() == null ? null : ex.error().vendorCode(),
                            ex.startOffsetNanos(), ex.endOffsetNanos(), ex.durationNanos()));
                    if (ex.sqlFingerprint() != null) {
                        lease.fpCounts.merge(ex.sqlFingerprint(), 1, Integer::sum);
                    }
                }
            }
            case JdbcCommitEvent c -> {
                observedEvents++;
                recordOp(c.leaseId(), new JdbcOperationRecord(
                        c.eventId(), c.leaseId(), c.requestId(), c.transactionId(),
                        null, null, null, "JDBC_COMMIT", c.jdbcMethod(), null, c.outcome(),
                        c.error() == null ? null : c.error().exceptionClass(),
                        c.error() == null ? null : c.error().sqlState(),
                        c.error() == null ? null : c.error().vendorCode(),
                        c.startOffsetNanos(), c.endOffsetNanos(), c.durationNanos()));
            }
            case JdbcRollbackEvent r -> {
                observedEvents++;
                recordOp(r.leaseId(), new JdbcOperationRecord(
                        r.eventId(), r.leaseId(), r.requestId(), r.transactionId(),
                        null, null, null, "JDBC_ROLLBACK", r.jdbcMethod(), r.rollbackScope(), r.outcome(),
                        r.error() == null ? null : r.error().exceptionClass(),
                        r.error() == null ? null : r.error().sqlState(),
                        r.error() == null ? null : r.error().vendorCode(),
                        r.startOffsetNanos(), r.endOffsetNanos(), r.durationNanos()));
            }
            case JdbcOtherEvent o -> {
                observedEvents++;
                recordOp(o.leaseId(), new JdbcOperationRecord(
                        o.eventId(), o.leaseId(), o.requestId(), o.transactionId(),
                        null, null, null, "JDBC_OTHER", o.jdbcMethod(), null, o.outcome(),
                        o.error() == null ? null : o.error().exceptionClass(),
                        o.error() == null ? null : o.error().sqlState(),
                        o.error() == null ? null : o.error().vendorCode(),
                        o.startOffsetNanos(), o.endOffsetNanos(), o.durationNanos()));
            }
            case LeaseReleaseEvent rel -> {
                observedEvents++;
                OpenLease lease = openLeases.remove(rel.leaseId());
                if (lease != null) {
                    completeLeaseLocked(lease, rel);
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
                for (OpenLease lease : openLeases.values()) {
                    if (lease.mysqlConnectionId == w.waiterConnId()) {
                        lease.hasLockWait = true;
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
                dirty = true;
            }
        }
    }

    private void recordOp(long leaseId, JdbcOperationRecord op) {
        OpenLease lease = openLeases.get(leaseId);
        if (lease != null) {
            lease.addOp(op);
        }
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
        Long txEnd = lease.transactionId == null ? null : txEndByTxId.get(lease.transactionId);
        boolean osivExtended = txEnd != null && endNanos - txEnd >= 5_000_000L;

        LiveLeaseItem item = new LiveLeaseItem(
                lease.leaseId, lease.mysqlConnectionId, lease.acquireStartNanos,
                lease.startOffsetNanos, endNanos, route,
                lease.hasLockWait, osivExtended, txEnd, List.copyOf(slices));
        pendingNewLeases.add(item);
        pushBounded(recentLeases, item, MAX_RECENT_LEASES);

        for (Map.Entry<String, Integer> entry : lease.fpCounts.entrySet()) {
            if (entry.getValue() >= N_PLUS_ONE_THRESHOLD) {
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
            synchronized (stateLock) {
                flushTickLocked(false);
            }
        } catch (RuntimeException ignored) {
            // Never let a transient tick serialization error kill the scheduled executor.
        }
    }

    private void flushTickLocked(boolean force) {
        if (completed && !force) {
            return;
        }
        long nowWallMs = System.currentTimeMillis();
        boolean heartbeatDue = (nowWallMs - lastEmitWallMs) >= 1_000L;
        if (!force && !dirty && !heartbeatDue) {
            return;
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

        List<PendingAlert> alertsToSend = deduplicateAlerts(pendingAlerts);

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

        hub.broadcastObject(captureId, "LIVE_TICK", tick);
        for (PendingAlert alert : alertsToSend) {
            LiveAlertMessage alertMsg = LiveAlertMessage.of(
                    captureId, ++seq, alert.severity(), alert.code(), alert.message(), alert.atOffsetNanos());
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

    private static final class OpenLease {
        final long leaseId;
        final long mysqlConnectionId;
        final long acquireStartNanos;
        final long startOffsetNanos;
        final Long requestId;
        final Long transactionId;
        final List<JdbcOperationRecord> ops = new ArrayList<>();
        final Map<String, Integer> fpCounts = new HashMap<>();
        boolean hasLockWait;

        OpenLease(long leaseId, long mysqlConnectionId, long acquireStartNanos, long startOffsetNanos,
                  Long requestId, Long transactionId) {
            this.leaseId = leaseId;
            this.mysqlConnectionId = mysqlConnectionId;
            this.acquireStartNanos = acquireStartNanos;
            this.startOffsetNanos = startOffsetNanos;
            this.requestId = requestId;
            this.transactionId = transactionId;
        }

        void addOp(JdbcOperationRecord op) {
            ops.add(op);
        }
    }
}
