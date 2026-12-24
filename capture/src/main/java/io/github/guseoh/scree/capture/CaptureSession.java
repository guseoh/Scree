package io.github.guseoh.scree.capture;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Owns one bounded capture and its single JSONL writer. */
public final class CaptureSession implements AutoCloseable {
    private final String captureId = UUID.randomUUID().toString();
    private final long originNanos = System.nanoTime();
    private final AtomicLong ids = new AtomicLong();
    private final AtomicLong eventIds = new AtomicLong();
    private final Object gate = new Object();
    private final ArrayBlockingQueue<Map<String, Object>> queue;
    private final Duration drainTimeout;
    private final Thread writerThread;
    final CaptureContext context = new CaptureContext();

    private volatile boolean accepting = true;
    private volatile boolean writerFailed;
    private volatile boolean drainTimedOut;
    private volatile boolean finished;
    private volatile long written;
    private long observed;
    private long dropped;
    private long active;
    private long openLeases;
    private Stop stop;

    public static CaptureSession open(Path path, int capacity, Duration drainTimeout) throws IOException {
        validateSettings(capacity, drainTimeout);
        Files.createDirectories(path.toAbsolutePath().getParent());
        Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return new CaptureSession(writer, capacity, drainTimeout);
    }

    CaptureSession(Writer writer, int capacity, Duration drainTimeout) {
        validateSettings(capacity, drainTimeout);
        this.queue = new ArrayBlockingQueue<>(capacity);
        this.drainTimeout = drainTimeout;
        Map<String, Object> start = event("CAPTURE_START", 0, 0);
        start.put("utcAnchor", Instant.now().toString());
        start.put("javaVersion", Runtime.version().toString());
        start.put("screeVersion", "0.1.0-SNAPSHOT");
        start.put("bufferCapacity", capacity);
        start.put("drainTimeoutMillis", drainTimeout.toMillis());
        writerThread = Thread.ofPlatform().daemon().name("scree-jsonl").start(() -> writeCapture(writer, start));
    }

    private static void validateSettings(int capacity, Duration drainTimeout) {
        if (capacity < 1 || drainTimeout.isZero() || drainTimeout.isNegative()) {
            throw new IllegalArgumentException("Capture capacity and drain timeout must be positive");
        }
    }

    long id() {
        return ids.incrementAndGet();
    }

    long now() {
        return System.nanoTime() - originNanos;
    }

    // Track the in-flight call even when it ultimately cannot enqueue an event.
    Observation begin() {
        synchronized (gate) {
            if (!accepting) {
                return null;
            }
            active++;
        }
        long threadId = Thread.currentThread().threadId();
        Long requestId = context.requestId();
        Long transactionId = context.transactionId();
        return new Observation(now(), threadId, requestId, transactionId);
    }

    void cancel(Observation call) {
        if (call != null) {
            synchronized (gate) {
                active--;
            }
        }
    }

    void record(Observation call, long end, String type, Map<String, Object> attributes,
                Throwable failure, int leaseDelta) {
        if (call == null) {
            return;
        }
        Map<String, Object> event = event(type, call.start(), end);
        event.put("jvmThreadId", call.threadId());
        putIfKnown(event, "requestId", call.requestId());
        putIfKnown(event, "transactionId", call.transactionId());
        event.putAll(attributes);
        if (failure != null) {
            event.put("error", safeError(failure));
        }
        synchronized (gate) {
            active--;
            if (!accepting) {
                return;
            }
            observed++;
            openLeases += leaseDelta;
            if (!queue.offer(event)) {
                dropped++;
            }
        }
    }

    static void putIfKnown(Map<String, Object> event, String key, Object value) {
        if (value != null) {
            event.put(key, value);
        }
    }

    private static Map<String, Object> safeError(Throwable failure) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("exceptionClass", failure.getClass().getName());
        if (failure instanceof SQLException sql) {
            try {
                String state = sql.getSQLState();
                if (state != null && state.matches("[A-Z0-9]{5}")) {
                    error.put("sqlState", state);
                }
                error.put("vendorCode", sql.getErrorCode());
            } catch (RuntimeException ignored) {
                // Preserve the original JDBC exception even for a custom SQLException implementation.
            }
        }
        return error;
    }

    private Map<String, Object> event(String type, long start, long end) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("schemaVersion", 1);
        event.put("captureId", captureId);
        event.put("eventId", eventIds.incrementAndGet());
        event.put("type", type);
        event.put("startOffsetNanos", start);
        event.put("endOffsetNanos", end);
        event.put("durationNanos", end - start);
        return event;
    }

    private void writeCapture(Writer output, Map<String, Object> start) {
        JsonMapper mapper = new JsonMapper();
        try (output) {
            writeLine(output, mapper, start);
            while (accepting || !queue.isEmpty()) {
                Map<String, Object> next = queue.poll(25, TimeUnit.MILLISECONDS);
                if (next != null) {
                    writeLine(output, mapper, next);
                    written++;
                }
            }
            output.flush();
            Summary summary = summary();
            Stop closed = stop;
            Map<String, Object> end = event("CAPTURE_END", closed.at(), now());
            end.put("status", summary.drained() ? "COMPLETE" : "INCOMPLETE");
            end.put("observed", summary.observed());
            end.put("written", summary.written());
            end.put("dropped", summary.dropped());
            end.put("unwritten", summary.unwritten());
            end.put("openLeases", summary.openLeases());
            end.put("inFlight", summary.inFlight());
            end.put("writerFailed", summary.writerFailed());
            end.put("drainTimedOut", summary.drainTimedOut());
            writeLine(output, mapper, end);
            output.flush();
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

    private static void writeLine(Writer output, JsonMapper mapper, Map<String, Object> event) throws IOException {
        output.write(mapper.writeValueAsString(event));
        output.write('\n');
    }

    private void seal() {
        synchronized (gate) {
            if (accepting) {
                stop = new Stop(now(), active);
                accepting = false;
            }
        }
    }

    @Override
    public void close() {
        seal();
        try {
            if (!writerThread.join(drainTimeout)) {
                drainTimedOut = true;
                writerThread.interrupt();
            }
        } catch (InterruptedException interrupted) {
            drainTimedOut = true;
            writerThread.interrupt();
            Thread.currentThread().interrupt();
        }
    }

    /** Reports failures even when the target cannot persist a CAPTURE_END record. */
    public Summary summary() {
        synchronized (gate) {
            long writtenCount = written;
            return new Summary(observed, writtenCount, dropped, observed - writtenCount - dropped, openLeases,
                    stop == null ? active : stop.inFlight(), writerFailed, drainTimedOut, finished);
        }
    }

    record Observation(long start, long threadId, Long requestId, Long transactionId) {}
    private record Stop(long at, long inFlight) {}

    public record Summary(long observed, long written, long dropped, long unwritten, long openLeases,
                          long inFlight, boolean writerFailed, boolean drainTimedOut, boolean finished) {
        public boolean complete() {
            return finished && drained();
        }

        private boolean drained() {
            return dropped == 0 && unwritten == 0 && openLeases == 0 && inFlight == 0
                    && !writerFailed && !drainTimedOut;
        }
    }
}
