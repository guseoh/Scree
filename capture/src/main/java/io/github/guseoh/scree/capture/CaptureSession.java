package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.HttpRequestEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.NormalizedSql;
import io.github.guseoh.scree.core.event.SafeError;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;

import java.io.IOException;
import java.io.Writer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Owns one bounded capture session and its single background batch-flushing JSONL writer.
 * Hot path avoids global monitors using a packed CAS state word, LongAdder counters, and non-blocking offer.
 *
 * <p>Measurement must never fail the application. {@link #begin()} and {@link #record} never throw; callers build
 * their event inside a guard and call {@link #abandon} when that fails. Failures are counted and reported.
 * Not final only so that tests in this package can inject failures; every constructor is package-private or private.
 */
public class CaptureSession implements AutoCloseable {
    private static final long ACCEPTING_BIT = 1L << 63;
    /** Repeated executions carry only this prefix; the first execution of a fingerprint carries the full template. */
    static final int REPEATED_TEMPLATE_LENGTH = 512;
    private static final int MAX_TRACKED_FULL_TEMPLATES = 10_000;
    private static final Pattern SQL_STATE_PATTERN = Pattern.compile("[A-Z0-9]{5}");
    private static final String SCREE_VERSION = resolveScreeVersion();

    private final String captureId;
    private final Instant startedAtUtc = Instant.now();
    private final long originNanos = System.nanoTime();
    private final CaptureConfig config;
    private final Path eventsPath;
    private final AtomicLong ids = new AtomicLong();
    private final int callSiteSampleEvery = sampleInterval();
    private final AtomicLong sampledLeases = new AtomicLong();

    private static int sampleInterval() {
        try {
            return Math.max(1, Integer.getInteger("scree.callSiteSampleEvery", 1));
        } catch (SecurityException ignored) {
            return 1;
        }
    }

    boolean sampleCallSite() {
        return sampleCallSite(CallSiteResolver.enabled());
    }

    boolean sampleCallSite(boolean enabled) {
        return enabled && (callSiteSampleEvery == 1 || sampledLeases.getAndIncrement() % callSiteSampleEvery == 0);
    }
    private final AtomicLong eventIds = new AtomicLong();
    private final AtomicLong pollIds = new AtomicLong();
    private final AtomicLong state = new AtomicLong(ACCEPTING_BIT);
    private final AtomicLong publishing = new AtomicLong();
    private final LongAdder observed = new LongAdder();
    private final LongAdder dropped = new LongAdder();
    /** Observations lost because the measurement code itself failed. */
    private final LongAdder observationFailures = new LongAdder();
    /** Executions recorded without SQL identity because the statement text could not be analyzed. */
    private final LongAdder sqlAnalysisFailures = new LongAdder();
    private final AtomicLong openLeases = new AtomicLong();
    private final AtomicLong written = new AtomicLong();
    private final AtomicLong sealedAt = new AtomicLong(-1L);
    private final AtomicLong sealedInFlight = new AtomicLong(-1L);
    private final ArrayBlockingQueue<ScreeEvent> queue;
    private final Set<String> fullTemplatesSent = ConcurrentHashMap.newKeySet();
    // Only deferred requests use this lock. Never retain servlet objects in a capture.
    private final Map<Observation, HttpRequestEvent> pendingHttp =
            new HashMap<>();
    private final Thread writerThread;
    final CaptureContext context = new CaptureContext();

    private volatile boolean sealPublished;
    private volatile boolean writerFailed;
    private volatile boolean drainTimedOut;
    private volatile boolean finished;

    public static CaptureSession open(Path path, int capacity, java.time.Duration drainTimeout) throws IOException {
        return open(path, CaptureConfig.of(capacity, drainTimeout));
    }

    public static CaptureSession open(Path eventsPath, CaptureConfig config) throws IOException {
        return open(UUID.randomUUID().toString(), eventsPath, config);
    }

    static CaptureSession open(String captureId, Path eventsPath, CaptureConfig config) throws IOException {
        Objects.requireNonNull(captureId, "captureId");
        Objects.requireNonNull(eventsPath, "eventsPath");
        Objects.requireNonNull(config, "config");
        Path absolute = eventsPath.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent == null) {
            throw new IllegalArgumentException("eventsPath must have a parent directory: " + absolute);
        }
        Files.createDirectories(parent);
        Writer writer = Files.newBufferedWriter(absolute, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            return new CaptureSession(captureId, absolute, writer, config);
        } catch (Throwable failure) {
            try {
                writer.close();
            } catch (IOException suppressed) {
                failure.addSuppressed(suppressed);
            }
            throw failure;
        }
    }

    CaptureSession(Writer writer, int capacity, java.time.Duration drainTimeout) {
        this(UUID.randomUUID().toString(), null, writer, CaptureConfig.of(capacity, drainTimeout));
    }

    CaptureSession(Writer writer, CaptureConfig config) {
        this(UUID.randomUUID().toString(), null, writer, config);
    }

    private CaptureSession(String captureId, Path eventsPath, Writer writer, CaptureConfig config) {
        this.captureId = Objects.requireNonNull(captureId, "captureId");
        this.eventsPath = eventsPath;
        this.config = Objects.requireNonNull(config, "config");
        this.queue = new ArrayBlockingQueue<>(config.capacity());
        markClock(false);
        CaptureStartEvent start = new CaptureStartEvent(
                ScreeEvent.SCHEMA_VERSION,
                captureId,
                eventIds.incrementAndGet(),
                "CAPTURE_START",
                0L,
                0L,
                0L,
                config.label(),
                config.tags(),
                startedAtUtc.toString(),
                Runtime.version().toString(),
                SCREE_VERSION,
                config.poolName(),
                config.maxPoolSize(),
                config.sqlFingerprintMode().name(),
                config.lockPollIntervalMs(),
                config.capacity(),
                config.drainTimeout().toMillis(), config.poolLimits()
        );
        writerThread = Thread.ofPlatform().daemon().name("scree-jsonl").start(() -> writeCapture(writer, start));
    }

    private static String resolveScreeVersion() {
        String impl = CaptureSession.class.getPackage().getImplementationVersion();
        return (impl == null || impl.isBlank()) ? "0.1.0-SNAPSHOT" : impl;
    }

    public String captureId() {
        return captureId;
    }

    public String label() {
        return config.label();
    }

    public Instant startedAtUtc() {
        return startedAtUtc;
    }

    public Path eventsPath() {
        return eventsPath;
    }

    public SqlFingerprintMode sqlFingerprintMode() {
        return config.sqlFingerprintMode();
    }

    public boolean isAccepting() {
        return (state.get() & ACCEPTING_BIT) != 0L;
    }

    long id() {
        return ids.incrementAndGet();
    }

    long nextEventId() {
        return eventIds.incrementAndGet();
    }

    long nextPollId() {
        return pollIds.incrementAndGet();
    }

    /** Enqueues a background observation (e.g., lock polling) without affecting active JDBC in-flight count. */
    void recordBackgroundEvent(ScreeEvent event) {
        if (event == null || !isAccepting()) {
            return;
        }
        publishing.incrementAndGet();
        try {
            if (!isAccepting()) {
                return;
            }
            observed.increment();
            if (!queue.offer(event)) {
                dropped.increment();
            }
        } finally {
            publishing.decrementAndGet();
        }
    }

    long now() {
        return System.nanoTime() - originNanos;
    }

    long elapsedMillis() {
        return TimeUnit.NANOSECONDS.toMillis(now());
    }

    /** Returns the active session, or null when there is none or it cannot be resolved. */
    static CaptureSession currentOrNull(Supplier<CaptureSession> sessionSupplier) {
        try {
            return sessionSupplier.get();
        } catch (Throwable failure) {
            return null;
        }
    }

    /** Starts one observation, or returns null when the caller should run without observing. Never throws. */
    Observation begin() {
        boolean entered = false;
        try {
            while (!entered) {
                long current = state.get();
                if ((current & ACCEPTING_BIT) == 0L) {
                    return null;
                }
                entered = state.compareAndSet(current, current + 1L);
            }
            long threadId = Thread.currentThread().threadId();
            Long requestId = context.requestId();
            Long transactionId = context.transactionId();
            return new Observation(now(), threadId, requestId, transactionId);
        } catch (Throwable failure) {
            if (entered) {
                state.decrementAndGet();
            }
            observationFailed();
            return null;
        }
    }

    /** Ends an observation whose event could not be built and counts the loss. */
    void abandon(Observation call) {
        cancel(call);
        observationFailed();
    }

    void observationFailed() {
        observationFailures.increment();
    }

    void sqlAnalysisFailed() {
        sqlAnalysisFailures.increment();
    }

    /**
     * Returns the template to store on one JDBC_EXECUTE event. Long templates are written in full only once per
     * fingerprint so that lookalike queries stay distinguishable without multiplying the size of every event.
     */
    String templateFor(NormalizedSql sql) {
        if (sql == null || sql.template() == null || sql.template().length() <= REPEATED_TEMPLATE_LENGTH) {
            return sql == null ? null : sql.template();
        }
        if (fullTemplatesSent.size() < MAX_TRACKED_FULL_TEMPLATES && fullTemplatesSent.add(sql.fingerprint())) {
            return sql.template();
        }
        return sql.template().substring(0, REPEATED_TEMPLATE_LENGTH);
    }

    void cancel(Observation call) {
        if (call != null) {
            state.decrementAndGet();
        }
    }

    /** Enqueues the event and ends the observation. Never throws. */
    void record(Observation call, ScreeEvent event, int leaseDelta) {
        if (call == null) {
            return;
        }
        if (!isAccepting()) {
            state.decrementAndGet();
            return;
        }
        publishing.incrementAndGet();
        try {
            if (!isAccepting()) {
                return;
            }
            observed.increment();
            if (leaseDelta != 0) {
                openLeases.addAndGet(leaseDelta);
            }
            if (!queue.offer(event)) {
                dropped.increment();
                if (event instanceof JdbcExecuteEvent ex && ex.sqlTemplate() != null
                        && ex.sqlTemplate().length() > REPEATED_TEMPLATE_LENGTH) {
                    fullTemplatesSent.remove(ex.sqlFingerprint()); // let a later execution carry the full text
                }
            }
        } catch (Throwable failure) {
            observationFailed();
        } finally {
            publishing.decrementAndGet();
            state.decrementAndGet();
        }
    }

    static SafeError safeError(Throwable failure) {
        if (failure == null) {
            return null;
        }
        String sqlState = null;
        Integer vendorCode = null;
        if (failure instanceof SQLException sql) {
            try {
                String rawState = sql.getSQLState();
                if (rawState != null && SQL_STATE_PATTERN.matcher(rawState).matches()) {
                    sqlState = rawState;
                }
                vendorCode = sql.getErrorCode();
            } catch (RuntimeException ignored) {
                // Preserve the original JDBC exception even for a custom SQLException implementation.
            }
        }
        return new SafeError(failure.getClass().getName(), sqlState, vendorCode);
    }

    private void writeCapture(Writer output, CaptureStartEvent start) {
        long flushIntervalNanos = config.flushInterval().toNanos();
        int batchSize = config.flushBatchSize();
        List<ScreeEvent> batch = new ArrayList<>(batchSize);
        long unFlushedCount = 0L;
        try (output; var generator = ScreeEventJson.generator(output)) {
            ScreeEventJson.writeLine(generator, start);
            generator.flush();
            long lastFlush = System.nanoTime();
            while (true) {
                boolean accepting = isAccepting();
                if (!accepting && sealPublished && publishing.get() == 0L && queue.isEmpty()) {
                    break;
                }
                long pollMs = accepting ? Math.min(25L, Math.max(1L, config.flushInterval().toMillis())) : 5L;
                ScreeEvent first = queue.poll(pollMs, TimeUnit.MILLISECONDS);
                if (first != null) {
                    batch.add(first);
                    if (batchSize > 1) {
                        queue.drainTo(batch, batchSize - 1);
                    }
                    for (ScreeEvent event : batch) {
                        ScreeEventJson.writeLine(generator, event);
                        unFlushedCount++;
                    }
                    boolean reachedBatch = batch.size() >= batchSize;
                    batch.clear();
                    long elapsed = System.nanoTime() - lastFlush;
                    if (reachedBatch || elapsed >= flushIntervalNanos || !isAccepting()) {
                        generator.flush();
                        written.addAndGet(unFlushedCount);
                        unFlushedCount = 0L;
                        lastFlush = System.nanoTime();
                    }
                } else if (System.nanoTime() - lastFlush >= flushIntervalNanos) {
                    generator.flush();
                    if (unFlushedCount > 0L) {
                        written.addAndGet(unFlushedCount);
                        unFlushedCount = 0L;
                    }
                    lastFlush = System.nanoTime();
                }
            }
            generator.flush();
            if (unFlushedCount > 0L) {
                written.addAndGet(unFlushedCount);
            }
            awaitSealPublished();
            Summary summary = summary();
            long stopAt = Math.max(0L, sealedAt.get());
            markClock(true);
            long endNow = Math.max(stopAt, now());
            CaptureEndEvent end = new CaptureEndEvent(
                    ScreeEvent.SCHEMA_VERSION,
                    captureId,
                    eventIds.incrementAndGet(),
                    "CAPTURE_END",
                    stopAt,
                    endNow,
                    endNow - stopAt,
                    summary.drained() ? "COMPLETE" : "INCOMPLETE",
                    summary.observed(),
                    summary.written(),
                    summary.dropped(),
                    summary.unwritten(),
                    summary.openLeases(),
                    summary.inFlight(),
                    summary.writerFailed(),
                    summary.drainTimedOut(),
                    summary.observationFailures(),
                    summary.sqlAnalysisFailures()
            );
            ScreeEventJson.writeLine(generator, end);
            generator.flush();
            writeMetaQuietly(summary, endNow);
        } catch (ClosedByInterruptException interruptedIo) {
            if (drainTimedOut) {
                seal();
            } else {
                writerFailed = true;
                seal();
            }
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException | Error failure) {
            writerFailed = true;
            seal();
        } catch (InterruptedException interrupted) {
            drainTimedOut = true;
            seal();
            Thread.currentThread().interrupt();
        } finally {
            finished = true;
        }
    }

    private void awaitSealPublished() {
        while (!sealPublished && !isAccepting()) {
            Thread.onSpinWait();
        }
    }

    private void writeMetaQuietly(Summary summary, long durationNanos) {
        if (eventsPath == null) {
            return;
        }
        Path metaPath = eventsPath.resolveSibling("meta.json");
        Path tmpPath = eventsPath.resolveSibling("meta.json.tmp");
        CaptureMeta meta = new CaptureMeta(
                ScreeEvent.SCHEMA_VERSION,
                captureId,
                config.label(),
                config.tags(),
                startedAtUtc.toString(),
                TimeUnit.NANOSECONDS.toMillis(durationNanos),
                summary.drained() ? "COMPLETE" : "INCOMPLETE",
                config.poolName(),
                config.maxPoolSize(),
                summary.toDto()
        );
        try {
            Files.writeString(tmpPath, ScreeEventJson.toJson(meta), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(tmpPath, metaPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(tmpPath, metaPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            try {
                Files.deleteIfExists(tmpPath);
            } catch (IOException suppressed) {
                // Best-effort cleanup of temp file.
            }
        }
    }

    private void markClock(boolean closing) {
        try {
            CaptureMarker.emit(captureId, originNanos, closing);
        } catch (Throwable ignored) {
            // JFR may be unavailable in a trimmed runtime. Capture must still work.
        }
    }

    void deferHttp(Observation call, HttpRequestEvent fallback) {
        synchronized (pendingHttp) {
            if (!isAccepting() || pendingHttp.size() >= config.capacity()) {
                record(call, fallback, 0);
            } else {
                pendingHttp.put(call, fallback);
            }
        }
    }

    void finishHttp(Observation call, int status, Throwable failure) {
        synchronized (pendingHttp) {
            var initial = pendingHttp.remove(call);
            if (initial == null) return;
            try {
                long end = now();
                var error = initial.error() != null ? initial.error() : safeError(failure);
                var event = new HttpRequestEvent(
                        initial.schemaVersion(), captureId, initial.eventId(), initial.type(),
                        call.start(), end, end - call.start(), call.threadId(), call.requestId(),
                        call.transactionId(), initial.httpMethod(), initial.route(), status,
                        error == null && status >= 100 && status < 400 ? "SUCCESS" : "FAILURE", error);
                record(call, event, 0);
            } catch (Throwable ignored) {
                abandon(call);
            }
        }
    }

    private void seal() {
        synchronized (pendingHttp) {
            pendingHttp.forEach((call, event) -> record(call, event, 0));
            pendingHttp.clear();
            sealQueue();
        }
    }

    private void sealQueue() {
        while (true) {
            long current = state.get();
            if ((current & ACCEPTING_BIT) == 0L) {
                return;
            }
            long next = current & ~ACCEPTING_BIT;
            if (state.compareAndSet(current, next)) {
                sealedAt.compareAndSet(-1L, now());
                sealedInFlight.compareAndSet(-1L, next);
                sealPublished = true;
                return;
            }
        }
    }

    @Override
    public void close() {
        seal();
        try {
            if (!writerThread.join(config.drainTimeout())) {
                drainTimedOut = true;
                writerThread.interrupt();
                writerThread.join(250L);
            }
        } catch (InterruptedException interrupted) {
            drainTimedOut = true;
            writerThread.interrupt();
            Thread.currentThread().interrupt();
        }
    }

    /** Reports failures even when the target cannot persist a CAPTURE_END record. */
    public Summary summary() {
        long obs = observed.sum();
        long wrt = written.get();
        long drp = dropped.sum();
        long recordedInFlight = sealedInFlight.get();
        long activeNow = state.get() & ~ACCEPTING_BIT;
        return new Summary(obs, wrt, drp, Math.max(0L, obs - wrt - drp), openLeases.get(),
                recordedInFlight >= 0L ? recordedInFlight : activeNow, writerFailed, drainTimedOut, finished,
                observationFailures.sum(), sqlAnalysisFailures.sum());
    }

    record Observation(long start, long threadId, Long requestId, Long transactionId) {}

    public record SummaryDto(
            long observedEvents,
            long writtenEvents,
            long droppedEvents,
            long unwrittenEvents,
            long openLeases,
            long inFlight,
            boolean writerFailed,
            boolean drainTimedOut,
            long observationFailures,
            long sqlAnalysisFailures
    ) {}

    record CaptureMeta(
            int schemaVersion,
            String captureId,
            String label,
            List<String> tags,
            String startedAtUtc,
            long durationMillis,
            String completeness,
            String poolName,
            Integer maxPoolSize,
            SummaryDto summary
    ) {}

    public record Summary(long observed, long written, long dropped, long unwritten, long openLeases,
                          long inFlight, boolean writerFailed, boolean drainTimedOut, boolean finished,
                          long observationFailures, long sqlAnalysisFailures) {
        public boolean complete() {
            return finished && drained();
        }

        public boolean drained() {
            return dropped == 0 && unwritten == 0 && openLeases == 0 && inFlight == 0
                    && !writerFailed && !drainTimedOut && observationFailures == 0;
        }

        public SummaryDto toDto() {
            return new SummaryDto(observed, written, dropped, unwritten, openLeases, inFlight, writerFailed, drainTimedOut,
                    observationFailures, sqlAnalysisFailures);
        }
    }
}
