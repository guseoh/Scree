package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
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
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

/**
 * Owns one bounded capture session and its single background batch-flushing JSONL writer.
 * Hot path avoids global monitors using a packed CAS state word, LongAdder counters, and non-blocking offer.
 */
public final class CaptureSession implements AutoCloseable {
    private static final long ACCEPTING_BIT = 1L << 63;
    private static final Pattern SQL_STATE_PATTERN = Pattern.compile("[A-Z0-9]{5}");
    private static final String SCREE_VERSION = resolveScreeVersion();

    private final String captureId;
    private final Instant startedAtUtc = Instant.now();
    private final long originNanos = System.nanoTime();
    private final CaptureConfig config;
    private final Path eventsPath;
    private final AtomicLong ids = new AtomicLong();
    private final AtomicLong eventIds = new AtomicLong();
    private final AtomicLong pollIds = new AtomicLong();
    private final AtomicLong state = new AtomicLong(ACCEPTING_BIT);
    private final AtomicLong publishing = new AtomicLong();
    private final LongAdder observed = new LongAdder();
    private final LongAdder dropped = new LongAdder();
    private final AtomicLong openLeases = new AtomicLong();
    private final AtomicLong written = new AtomicLong();
    private final AtomicLong sealedAt = new AtomicLong(-1L);
    private final AtomicLong sealedInFlight = new AtomicLong(-1L);
    private final ArrayBlockingQueue<ScreeEvent> queue;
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
                config.drainTimeout().toMillis()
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

    Observation begin() {
        while (true) {
            long current = state.get();
            if ((current & ACCEPTING_BIT) == 0L) {
                return null;
            }
            if (state.compareAndSet(current, current + 1L)) {
                break;
            }
        }
        long threadId = Thread.currentThread().threadId();
        Long requestId = context.requestId();
        Long transactionId = context.transactionId();
        return new Observation(now(), threadId, requestId, transactionId);
    }

    void cancel(Observation call) {
        if (call != null) {
            state.decrementAndGet();
        }
    }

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
            }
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
        try (output) {
            ScreeEventJson.writeLine(output, start);
            output.flush();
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
                        ScreeEventJson.writeLine(output, event);
                        unFlushedCount++;
                    }
                    boolean reachedBatch = batch.size() >= batchSize;
                    batch.clear();
                    long elapsed = System.nanoTime() - lastFlush;
                    if (reachedBatch || elapsed >= flushIntervalNanos || !isAccepting()) {
                        output.flush();
                        written.addAndGet(unFlushedCount);
                        unFlushedCount = 0L;
                        lastFlush = System.nanoTime();
                    }
                } else if (System.nanoTime() - lastFlush >= flushIntervalNanos) {
                    output.flush();
                    if (unFlushedCount > 0L) {
                        written.addAndGet(unFlushedCount);
                        unFlushedCount = 0L;
                    }
                    lastFlush = System.nanoTime();
                }
            }
            output.flush();
            if (unFlushedCount > 0L) {
                written.addAndGet(unFlushedCount);
            }
            awaitSealPublished();
            Summary summary = summary();
            long stopAt = Math.max(0L, sealedAt.get());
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
                    summary.drainTimedOut()
            );
            ScreeEventJson.writeLine(output, end);
            output.flush();
            writeMetaQuietly(summary, endNow);
        } catch (ClosedByInterruptException interruptedIo) {
            if (drainTimedOut) {
                seal();
            } else {
                writerFailed = true;
                seal();
            }
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException failure) {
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

    private void seal() {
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
                recordedInFlight >= 0L ? recordedInFlight : activeNow, writerFailed, drainTimedOut, finished);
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
            boolean drainTimedOut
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
                          long inFlight, boolean writerFailed, boolean drainTimedOut, boolean finished) {
        public boolean complete() {
            return finished && drained();
        }

        public boolean drained() {
            return dropped == 0 && unwritten == 0 && openLeases == 0 && inFlight == 0
                    && !writerFailed && !drainTimedOut;
        }

        public SummaryDto toDto() {
            return new SummaryDto(observed, written, dropped, unwritten, openLeases, inFlight, writerFailed, drainTimedOut);
        }
    }
}
