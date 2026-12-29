package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.SqlFingerprintMode;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Manages the dynamic lifecycle of short-window capture sessions without restarting the target JVM.
 * At most one active session exists at a time. When IDLE, current() returns null via a volatile read.
 */
public final class CaptureController implements AutoCloseable {
    private static final DateTimeFormatter ID_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final Path capturesDir;
    private final String appName;
    private final Supplier<PoolInfo> poolInfoSupplier;
    private final PoolMetricsSupplier poolMetrics;
    private final Duration drainTimeout;
    private final Supplier<LockPoller.Factory> lockPollerFactorySupplier;
    private final ScheduledExecutorService scheduler;
    private final Object lifecycleLock = new Object();
    private final AtomicReference<CaptureSession> active = new AtomicReference<>();

    private volatile State state = State.IDLE;
    private volatile boolean closed;
    private volatile Integer activeDurationLimitSec;
    private volatile ScheduledFuture<?> autoStopTask;
    private volatile LockPoller activePoller;
    private volatile StopResult lastCompleted;

    public CaptureController(Path capturesDir, String appName, String poolName,
                             Integer maxPoolSize, PoolMetricsSupplier poolMetrics) {
        this(capturesDir, appName, poolName, maxPoolSize, poolMetrics, CaptureConfig.DEFAULT_DRAIN_TIMEOUT, null);
    }

    public CaptureController(Path capturesDir, String appName, String poolName,
                             Integer maxPoolSize, PoolMetricsSupplier poolMetrics, Duration drainTimeout) {
        this(capturesDir, appName, poolName, maxPoolSize, poolMetrics, drainTimeout, null);
    }

    public CaptureController(Path capturesDir, String appName, String poolName,
                             Integer maxPoolSize, PoolMetricsSupplier poolMetrics, Duration drainTimeout,
                             MySqlLockPoller.MonitorConnectionFactory monitorConnectionFactory) {
        this(capturesDir, appName,
                () -> new PoolInfo(poolName, maxPoolSize),
                poolMetrics,
                drainTimeout,
                () -> monitorConnectionFactory);
    }

    public CaptureController(Path capturesDir, String appName,
                             Supplier<PoolInfo> poolInfoSupplier,
                             PoolMetricsSupplier poolMetrics,
                             Duration drainTimeout,
                             Supplier<MySqlLockPoller.MonitorConnectionFactory> monitorFactorySupplier) {
        this(capturesDir, appName, poolInfoSupplier, poolMetrics, drainTimeout,
                wrapMonitorSupplier(monitorFactorySupplier), true);
    }

    public static CaptureController withPollerFactory(Path capturesDir, String appName,
                                                      Supplier<PoolInfo> poolInfoSupplier,
                                                      PoolMetricsSupplier poolMetrics,
                                                      Duration drainTimeout,
                                                      Supplier<LockPoller.Factory> lockPollerFactorySupplier) {
        return new CaptureController(capturesDir, appName, poolInfoSupplier, poolMetrics,
                drainTimeout, lockPollerFactorySupplier, true);
    }

    private CaptureController(Path capturesDir, String appName,
                              Supplier<PoolInfo> poolInfoSupplier,
                              PoolMetricsSupplier poolMetrics,
                              Duration drainTimeout,
                              Supplier<LockPoller.Factory> lockPollerFactorySupplier,
                              boolean ignored) {
        this.capturesDir = Objects.requireNonNull(capturesDir, "capturesDir").toAbsolutePath();
        this.appName = appName;
        this.poolInfoSupplier = poolInfoSupplier == null ? () -> PoolInfo.UNKNOWN : poolInfoSupplier;
        this.poolMetrics = poolMetrics == null ? PoolMetricsSupplier.NONE : poolMetrics;
        this.drainTimeout = Objects.requireNonNull(drainTimeout, "drainTimeout");
        this.lockPollerFactorySupplier = lockPollerFactorySupplier == null ? () -> null : lockPollerFactorySupplier;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable ->
                Thread.ofPlatform().daemon().name("scree-capture-timer").unstarted(runnable));
    }

    private static Supplier<LockPoller.Factory> wrapMonitorSupplier(
            Supplier<MySqlLockPoller.MonitorConnectionFactory> supplier) {
        if (supplier == null) {
            return () -> null;
        }
        return () -> {
            MySqlLockPoller.MonitorConnectionFactory mf = supplier.get();
            return mf == null ? null : (session, interval) -> new MySqlLockPoller(session, mf, interval);
        };
    }

    /** Fast-path lookup called on every JDBC/HTTP/TX boundary. Returns null when IDLE. */
    public CaptureSession current() {
        return active.get();
    }

    public StartResult start(StartRequest request) throws IOException {
        Objects.requireNonNull(request, "request");
        if (request.durationSeconds() != null && request.durationSeconds() <= 0) {
            throw new IllegalArgumentException("durationSeconds must be positive");
        }
        int capacity = request.bufferCapacity() == null ? CaptureConfig.DEFAULT_CAPACITY : request.bufferCapacity();
        SqlFingerprintMode mode = request.sqlFingerprintMode() == null
                ? SqlFingerprintMode.NORMALIZED : request.sqlFingerprintMode();
        PoolInfo poolInfo = resolvePoolInfo();
        LockPoller.Factory pollerFactory = resolveLockPollerFactory();
        Integer pollInterval = (pollerFactory != null
                && request.lockPolling() != null && request.lockPolling().enabled())
                ? MySqlLockPoller.clampInterval(
                        request.lockPolling().intervalMs() == null
                                ? MySqlLockPoller.DEFAULT_INTERVAL_MS
                                : request.lockPolling().intervalMs())
                : null;
        // Validate and construct CaptureConfig BEFORE changing controller state so invalid requests leave IDLE intact.
        CaptureConfig config = new CaptureConfig(
                request.label(),
                request.tags(),
                capacity,
                drainTimeout,
                CaptureConfig.DEFAULT_FLUSH_INTERVAL,
                CaptureConfig.DEFAULT_FLUSH_BATCH_SIZE,
                mode,
                poolInfo.poolName(),
                poolInfo.maxPoolSize(),
                pollInterval, poolInfo.limits()
        );

        synchronized (lifecycleLock) {
            if (closed) {
                throw new IllegalStateException("CaptureController is closed");
            }
            if (active.get() != null || state == State.STARTING || state == State.DRAINING) {
                throw new CaptureAlreadyRunningException("A capture session is already running");
            }
            state = State.STARTING;
            String captureId = generateCaptureId();
            Path eventsPath = capturesDir.resolve(captureId).resolve("events.jsonl");
            CaptureSession session;
            try {
                session = CaptureSession.open(captureId, eventsPath, config);
            } catch (IOException | RuntimeException failure) {
                state = State.FAILED;
                throw failure;
            }
            LockPoller poller = null;
            try {
                active.set(session);
                activeDurationLimitSec = request.durationSeconds();
                if (pollInterval != null && pollerFactory != null) {
                    poller = pollerFactory.create(session, pollInterval);
                    activePoller = poller;
                    poller.start();
                }
                if (request.durationSeconds() != null) {
                    autoStopTask = scheduler.schedule(this::stopQuietly, request.durationSeconds(), TimeUnit.SECONDS);
                }
                state = State.CAPTURING;
                return new StartResult(captureId, state.name(), eventsPath.toString());
            } catch (RuntimeException failure) {
                activePoller = null;
                active.set(null);
                activeDurationLimitSec = null;
                state = State.FAILED;
                if (poller != null) {
                    try {
                        poller.close();
                    } catch (RuntimeException suppressed) {
                        failure.addSuppressed(suppressed);
                    }
                }
                try {
                    session.close();
                } catch (RuntimeException suppressed) {
                    failure.addSuppressed(suppressed);
                }
                throw failure;
            }
        }
    }

    public StopResult stop() {
        CaptureSession session;
        LockPoller poller;
        synchronized (lifecycleLock) {
            session = active.get();
            if (session == null) {
                throw new NoActiveCaptureException("No active capture session to stop");
            }
            state = State.DRAINING;
            ScheduledFuture<?> timer = autoStopTask;
            autoStopTask = null;
            if (timer != null) {
                timer.cancel(false);
            }
            poller = activePoller;
            activePoller = null;
            active.set(null);
            activeDurationLimitSec = null;
        }
        try {
            // Stop poller before sealing session so the final poll sample drains cleanly with inFlight == 0.
            if (poller != null) {
                try {
                    poller.close();
                } catch (RuntimeException ignored) {
                    // Always proceed to close the session and return controller to IDLE.
                }
            }
            session.close();
            CaptureSession.Summary summary = session.summary();
            String finalState = (!summary.writerFailed() && !summary.drainTimedOut())
                    ? State.COMPLETED.name() : State.FAILED.name();
            String completeness = summary.drained() ? "COMPLETE" : "INCOMPLETE";
            StopResult result = new StopResult(session.captureId(), finalState, completeness, summary);
            synchronized (lifecycleLock) {
                lastCompleted = result;
            }
            return result;
        } finally {
            synchronized (lifecycleLock) {
                state = State.IDLE;
            }
        }
    }

    public StatusSnapshot status() {
        State currentState;
        CaptureSession session;
        Integer limitSec;
        synchronized (lifecycleLock) {
            currentState = state;
            session = active.get();
            limitSec = activeDurationLimitSec;
        }
        PoolInfo poolInfo = resolvePoolInfo();
        PoolMetrics metrics = poolMetrics.read();
        ActiveCaptureInfo info = null;
        if (session != null) {
            CaptureSession.Summary summary = session.summary();
            info = new ActiveCaptureInfo(
                    session.captureId(),
                    session.label(),
                    session.startedAtUtc().toString(),
                    session.elapsedMillis(),
                    limitSec,
                    summary.observed(),
                    summary.dropped(),
                    summary.openLeases()
            );
        }
        return new StatusSnapshot(
                currentState.name(),
                appName,
                poolInfo.poolName(),
                poolInfo.maxPoolSize(),
                metrics.activeConnections(),
                metrics.pendingThreads(),
                info
        );
    }

    private PoolInfo resolvePoolInfo() {
        PoolInfo info = poolInfoSupplier.get();
        return info == null ? PoolInfo.UNKNOWN : info;
    }

    private LockPoller.Factory resolveLockPollerFactory() {
        return lockPollerFactorySupplier.get();
    }

    public StopResult lastCompleted() {
        return lastCompleted;
    }

    private void stopQuietly() {
        try {
            stop();
        } catch (NoActiveCaptureException ignored) {
            // Already stopped manually before timer elapsed.
        }
    }

    private static String generateCaptureId() {
        String ts = ID_TIME_FORMAT.format(java.time.Instant.now());
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        return ts + "-" + suffix;
    }

    @Override
    public void close() {
        synchronized (lifecycleLock) {
            closed = true;
        }
        if (active.get() != null) {
            stopQuietly();
        }
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(3, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            scheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    public enum State {
        IDLE,
        STARTING,
        CAPTURING,
        DRAINING,
        COMPLETED,
        FAILED
    }

    public record LockPollingConfig(boolean enabled, Integer intervalMs) {}

    public record StartRequest(
            String label,
            List<String> tags,
            Integer durationSeconds,
            Integer bufferCapacity,
            SqlFingerprintMode sqlFingerprintMode,
            LockPollingConfig lockPolling
    ) {}

    public record StartResult(String captureId, String state, String eventsPath) {}

    public record StopResult(String captureId, String state, String completeness, CaptureSession.Summary summary) {}

    public record ActiveCaptureInfo(
            String captureId,
            String label,
            String startedAtUtc,
            long elapsedMs,
            Integer durationLimitSec,
            long observedEvents,
            long droppedEvents,
            long openLeases
    ) {}

    public record StatusSnapshot(
            String state,
            String appName,
            String poolName,
            Integer maxPoolSize,
            Integer activeConnections,
            Integer pendingThreads,
            ActiveCaptureInfo currentCapture
    ) {}

    public record PoolInfo(String poolName, Integer maxPoolSize, java.util.Map<String, Integer> limits) {
        public PoolInfo(String name, Integer max) {
            this(name, max, name != null && max != null ? java.util.Map.of(name, max) : java.util.Map.of());
        }
        public static final PoolInfo UNKNOWN = new PoolInfo(null, null);
    }

    public record PoolMetrics(Integer activeConnections, Integer pendingThreads) {
        public static final PoolMetrics UNKNOWN = new PoolMetrics(null, null);
    }

    @FunctionalInterface
    public interface PoolMetricsSupplier {
        PoolMetricsSupplier NONE = () -> PoolMetrics.UNKNOWN;

        PoolMetrics read();
    }

    public static final class CaptureAlreadyRunningException extends IllegalStateException {
        public CaptureAlreadyRunningException(String message) {
            super(message);
        }
    }

    public static final class NoActiveCaptureException extends IllegalStateException {
        public NoActiveCaptureException(String message) {
            super(message);
        }
    }
}
