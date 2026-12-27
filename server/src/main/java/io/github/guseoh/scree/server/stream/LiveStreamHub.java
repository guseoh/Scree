package io.github.guseoh.scree.server.stream;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureOverview;
import io.github.guseoh.scree.server.store.CaptureStore;
import io.github.guseoh.scree.server.store.StoreModels.CaptureSummaryView;
import io.github.guseoh.scree.server.store.StoreModels.PollGapView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineLaneView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineLeaseView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineView;
import io.github.guseoh.scree.server.stream.LiveModels.CaptureCompletedMessage;
import io.github.guseoh.scree.server.stream.LiveModels.CaptureCompletedSummary;
import io.github.guseoh.scree.server.stream.LiveModels.LiveFailedAcquireItem;
import io.github.guseoh.scree.server.stream.LiveModels.LiveKpis;
import io.github.guseoh.scree.server.stream.LiveModels.LiveLeaseItem;
import io.github.guseoh.scree.server.stream.LiveModels.LiveSnapshotMessage;
import jakarta.websocket.CloseReason;
import jakarta.websocket.Session;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Per-capture WebSocket broadcast hub with bounded per-client send queues and atomic registry management.
 * Slow consumers never block the ingester or fast consumers: oldest queued LIVE_TICK frames
 * are evicted first, while SNAPSHOT and CAPTURE_COMPLETED/FAILED control frames are preserved.
 */
public final class LiveStreamHub implements AutoCloseable {
    public static final int DEFAULT_MAX_CLIENT_QUEUE = 32;
    private static final double NANOS_PER_MS = 1_000_000.0;
    private static final JsonMapper JSON = new JsonMapper();

    private final CaptureStore store;
    private final int maxQueueSize;
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<ClientConnection>> clientsByCapture = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Supplier<LiveSnapshotMessage>> snapshotProviders = new ConcurrentHashMap<>();
    private final AtomicLong droppedTickCount = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();

    public LiveStreamHub(CaptureStore store) {
        this(store, DEFAULT_MAX_CLIENT_QUEUE);
    }

    public LiveStreamHub(CaptureStore store, int maxQueueSize) {
        this.store = Objects.requireNonNull(store, "store");
        this.maxQueueSize = Math.max(4, maxQueueSize);
    }

    public void registerSnapshotProvider(String captureId, Supplier<LiveSnapshotMessage> provider) {
        snapshotProviders.put(captureId, provider);
    }

    public void unregisterSnapshotProvider(String captureId) {
        snapshotProviders.remove(captureId);
    }

    public void register(String captureId, Session session) {
        if (closed.get()) {
            closeQuietly(session);
            return;
        }
        ClientConnection conn = new ClientConnection(captureId, text -> sendText(session, text), () -> closeQuietly(session), maxQueueSize);
        conn.attachSession(session);
        if (!registerConnection(captureId, conn)) {
            closeQuietly(session);
            return;
        }
        enqueueInitialState(captureId, conn);
    }

    /** Registers a custom sender connection (also used directly in unit tests for backpressure checks). */
    ClientConnection registerConnection(String captureId, FrameSender sender, Runnable closer) {
        ClientConnection conn = new ClientConnection(captureId, sender, closer, maxQueueSize);
        registerConnection(captureId, (ClientConnection) conn, true);
        return conn;
    }

    private boolean registerConnection(String captureId, ClientConnection conn) {
        return registerConnection(captureId, conn, false);
    }

    private boolean registerConnection(String captureId, ClientConnection conn, boolean allowReturn) {
        if (closed.get() && !allowReturn) {
            return false;
        }
        clientsByCapture.compute(captureId, (id, existing) -> {
            CopyOnWriteArrayList<ClientConnection> list = existing != null ? existing : new CopyOnWriteArrayList<>();
            list.add(conn);
            return list;
        });
        if (closed.get()) {
            removeConnection(captureId, conn);
            return false;
        }
        conn.start();
        return true;
    }

    public void unregister(String captureId, Session session) {
        CopyOnWriteArrayList<ClientConnection> list = clientsByCapture.get(captureId);
        if (list == null) {
            return;
        }
        for (ClientConnection conn : list) {
            if (conn.matchesSession(session)) {
                removeConnection(captureId, conn);
            }
        }
    }

    void removeConnection(String captureId, ClientConnection conn) {
        clientsByCapture.computeIfPresent(captureId, (id, list) -> {
            list.remove(conn);
            return list.isEmpty() ? null : list;
        });
        conn.close();
    }

    public void handleClientMessage(String captureId, Session session, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        try {
            JsonNode root = JSON.readTree(text);
            String type = root.hasNonNull("type") ? root.get("type").asString() : "";
            if ("RESYNC".equals(type)) {
                ClientConnection conn = findConnection(captureId, session);
                if (conn != null) {
                    sendSnapshotTo(captureId, conn);
                }
            }
        } catch (RuntimeException ignored) {
            // Ignore malformed client control frames without disconnecting other clients.
        }
    }

    public void broadcastObject(String captureId, String type, Object payload) {
        broadcast(captureId, type, JSON.writeValueAsString(payload));
    }

    public void broadcast(String captureId, String type, String json) {
        CopyOnWriteArrayList<ClientConnection> list = clientsByCapture.get(captureId);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (ClientConnection conn : list) {
            if (!conn.enqueue(type, json)) {
                removeConnection(captureId, conn);
            }
        }
    }

    public long droppedTickCount() {
        return droppedTickCount.get();
    }

    public int connectedClientCount(String captureId) {
        CopyOnWriteArrayList<ClientConnection> list = clientsByCapture.get(captureId);
        return list == null ? 0 : list.size();
    }

    private void enqueueInitialState(String captureId, ClientConnection conn) {
        Supplier<LiveSnapshotMessage> liveProvider = snapshotProviders.get(captureId);
        if (liveProvider != null) {
            LiveSnapshotMessage snapshot = liveProvider.get();
            if (snapshot != null) {
                conn.enqueue("SNAPSHOT", JSON.writeValueAsString(snapshot));
            }
            return;
        }
        Optional<CaptureSummaryView> stored = store.findCapture(captureId);
        if (stored.isEmpty()) {
            LiveSnapshotMessage empty = LiveSnapshotMessage.of(
                    captureId, 0L, "NOT_FOUND", "INCOMPLETE", captureId, null, null,
                    new LiveKpis(0L, 0, null, 0L, 0L, 0.0, 0.0, 0, 0),
                    List.of(), List.of(), List.of());
            conn.enqueue("SNAPSHOT", JSON.writeValueAsString(empty));
            return;
        }
        LiveSnapshotMessage snapshot = buildStoredSnapshot(stored.get());
        conn.enqueue("SNAPSHOT", JSON.writeValueAsString(snapshot));
        CaptureSummaryView run = stored.get();
        if ("COMPLETED".equals(run.status()) || "FAILED".equals(run.status())) {
            CaptureCompletedSummary summary = new CaptureCompletedSummary(
                    run.observedEvents(), run.writtenEvents(), run.droppedEvents(), run.openLeases());
            CaptureCompletedMessage done = "FAILED".equals(run.status())
                    ? CaptureCompletedMessage.failed(captureId, 1L, run.completeness(), summary)
                    : CaptureCompletedMessage.completed(captureId, 1L, run.completeness(), summary);
            conn.enqueue(done.type(), JSON.writeValueAsString(done));
        }
    }

    private void sendSnapshotTo(String captureId, ClientConnection conn) {
        Supplier<LiveSnapshotMessage> liveProvider = snapshotProviders.get(captureId);
        if (liveProvider != null) {
            LiveSnapshotMessage snapshot = liveProvider.get();
            if (snapshot != null) {
                conn.enqueue("SNAPSHOT", JSON.writeValueAsString(snapshot));
            }
            return;
        }
        store.findCapture(captureId)
                .map(this::buildStoredSnapshot)
                .ifPresent(snap -> conn.enqueue("SNAPSHOT", JSON.writeValueAsString(snap)));
    }

    private LiveSnapshotMessage buildStoredSnapshot(CaptureSummaryView run) {
        Optional<CaptureOverview> overviewOpt = store.findOverview(run.captureId());
        long durationNanos = run.durationNanos();
        long winFrom = Math.max(0L, durationNanos - 30_000_000_000L);
        Optional<TimelineView> timelineOpt = store.findTimeline(run.captureId(), winFrom, durationNanos, null, false, 1_000);

        List<LiveLeaseItem> recentLeases = new ArrayList<>();
        List<LiveFailedAcquireItem> recentFailed = new ArrayList<>();
        List<PollGapView> pollGaps = List.of();
        if (timelineOpt.isPresent()) {
            TimelineView tv = timelineOpt.get();
            for (TimelineLaneView lane : tv.lanes()) {
                for (TimelineLeaseView l : lane.leases()) {
                    recentLeases.add(new LiveLeaseItem(
                            l.leaseId(), lane.mysqlConnectionId(), l.acquireStartNanos(),
                            l.startOffsetNanos(), l.endOffsetNanos(), l.route(),
                            l.hasLockWait(), l.osivExtended(), l.txEndOffsetNanos(), l.slices(),
                            l.postTxIdleHold()));
                }
            }
            tv.failedAcquires().forEach(f -> recentFailed.add(new LiveFailedAcquireItem(
                    f.acquireAttemptId(), f.requestId(), f.route(),
                    f.startOffsetNanos(), f.endOffsetNanos(), f.errorClass())));
            pollGaps = tv.pollGaps();
        }
        double acqP95 = overviewOpt.map(o -> o.acquireWaitMs().p95()).orElse(0.0);
        double leaseP95 = overviewOpt.map(o -> o.leaseDurationMs().p95()).orElse(0.0);
        int activeLeases = "CAPTURING".equals(run.status()) ? (int) run.openLeases() : 0;
        LiveKpis kpis = new LiveKpis(
                Math.round(durationNanos / NANOS_PER_MS),
                activeLeases, run.maxPoolSize(), run.observedEvents(), run.droppedEvents(),
                acqP95, leaseP95, 0, 0);
        return LiveSnapshotMessage.of(
                run.captureId(), 0L, run.status(), run.completeness(),
                run.label(), run.poolName(), run.maxPoolSize(), kpis,
                List.copyOf(recentLeases), List.copyOf(recentFailed), pollGaps);
    }

    private ClientConnection findConnection(String captureId, Session session) {
        CopyOnWriteArrayList<ClientConnection> list = clientsByCapture.get(captureId);
        if (list == null) {
            return null;
        }
        for (ClientConnection conn : list) {
            if (conn.matchesSession(session)) {
                return conn;
            }
        }
        return null;
    }

    private static void sendText(Session session, String text) throws IOException {
        if (!session.isOpen()) {
            throw new IOException("WebSocket session is closed");
        }
        session.getBasicRemote().sendText(text);
    }

    private static void closeQuietly(Session session) {
        if (session == null) {
            return;
        }
        try {
            if (session.isOpen()) {
                session.close(new CloseReason(CloseReason.CloseCodes.NORMAL_CLOSURE, "closed"));
            }
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (CopyOnWriteArrayList<ClientConnection> list : clientsByCapture.values()) {
            for (ClientConnection conn : list) {
                conn.close();
            }
            list.clear();
        }
        clientsByCapture.clear();
        snapshotProviders.clear();
    }

    @FunctionalInterface
    interface FrameSender {
        void send(String json) throws IOException;
    }

    private record QueuedFrame(String type, String json) {}

    final class ClientConnection implements AutoCloseable {
        private final String captureId;
        private final FrameSender sender;
        private final Runnable closer;
        private final int capacity;
        private final ArrayDeque<QueuedFrame> queue;
        private final Object lock = new Object();
        private Session session;
        private volatile boolean active = true;
        private Thread senderThread;

        ClientConnection(String captureId, FrameSender sender, Runnable closer, int capacity) {
            this.captureId = captureId;
            this.sender = sender;
            this.closer = closer;
            this.capacity = capacity;
            this.queue = new ArrayDeque<>(capacity);
        }

        void attachSession(Session session) {
            this.session = session;
        }

        boolean matchesSession(Session candidate) {
            return candidate != null && candidate == this.session;
        }

        void start() {
            senderThread = Thread.ofVirtual()
                    .name("scree-ws-send-" + captureId)
                    .start(this::drainLoop);
        }

        boolean enqueue(String type, String json) {
            synchronized (lock) {
                if (!active) {
                    return false;
                }
                if (queue.size() >= capacity) {
                    if ("LIVE_TICK".equals(type)) {
                        evictFirstOfTypeLocked("LIVE_TICK");
                        droppedTickCount.incrementAndGet();
                        if (queue.size() >= capacity) {
                            return true;
                        }
                    } else {
                        // Prefer dropping oldest LIVE_TICK, then ALERT; never evict SNAPSHOT/CAPTURE_COMPLETED/FAILED.
                        if (!evictFirstOfTypeLocked("LIVE_TICK") && !evictFirstOfTypeLocked("ALERT")) {
                            return true;
                        }
                    }
                }
                queue.addLast(new QueuedFrame(type, json));
                lock.notifyAll();
                return true;
            }
        }

        private boolean evictFirstOfTypeLocked(String frameType) {
            Iterator<QueuedFrame> it = queue.iterator();
            while (it.hasNext()) {
                if (frameType.equals(it.next().type())) {
                    it.remove();
                    return true;
                }
            }
            return false;
        }

        private void drainLoop() {
            try {
                while (true) {
                    QueuedFrame frame;
                    synchronized (lock) {
                        while (active && queue.isEmpty()) {
                            lock.wait();
                        }
                        if (!active && queue.isEmpty()) {
                            return;
                        }
                        frame = queue.pollFirst();
                    }
                    if (frame != null) {
                        sender.send(frame.json());
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException sendError) {
                // Client disconnected or stalled beyond transport tolerance; remove safely.
            } finally {
                synchronized (lock) {
                    active = false;
                    queue.clear();
                    lock.notifyAll();
                }
                closer.run();
                removeConnection(captureId, this);
            }
        }

        @Override
        public void close() {
            synchronized (lock) {
                if (!active) {
                    return;
                }
                active = false;
                lock.notifyAll();
            }
            if (senderThread != null) {
                senderThread.interrupt();
            }
            closer.run();
        }
    }
}
