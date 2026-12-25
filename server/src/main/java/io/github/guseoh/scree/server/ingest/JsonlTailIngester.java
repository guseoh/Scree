package io.github.guseoh.scree.server.ingest;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.JsonlEventParser;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.server.store.CaptureStore;
import io.github.guseoh.scree.server.store.StoreModels.IngestCheckpoint;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Tails an actively appended events.jsonl file by byte offset, buffering incomplete trailing lines
 * until a newline byte (0x0A) arrives so UTF-8 multibyte characters and partial JSON never break.
 * All polling is serialized under pollLock; external callers await completion via awaitFinalized().
 */
public final class JsonlTailIngester implements AutoCloseable {
    public static final int DEFAULT_MAX_BATCH_SIZE = 500;
    public static final Duration DEFAULT_POLL_INTERVAL = Duration.ofMillis(75);
    static final int MAX_LINE_BYTES = 4 * 1024 * 1024;

    private final String captureId;
    private final Path eventsPath;
    private final CaptureStore store;
    private final Consumer<List<ScreeEvent>> onBatch;
    private final Consumer<AnalyzedCapture> onComplete;
    private final int maxBatchSize;
    private final Duration pollInterval;
    private final Object pollLock = new Object();
    private final ByteArrayOutputStream partialBuffer = new ByteArrayOutputStream(1024);
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean finalized = new AtomicBoolean();
    private final CountDownLatch finalizedLatch = new CountDownLatch(1);

    private long fileOffset;
    private long committedOffset;
    private long lastEventId;
    private long lastErrorLogWallMs;
    private CaptureAnalyzer.StreamAccumulator liveAccumulator;
    private boolean finalizedFromStream;
    private Thread tailThread;

    public JsonlTailIngester(String captureId, Path eventsPath, CaptureStore store,
                             Consumer<List<ScreeEvent>> onBatch,
                             Consumer<AnalyzedCapture> onComplete) {
        this(captureId, eventsPath, store, onBatch, onComplete,
                DEFAULT_MAX_BATCH_SIZE, DEFAULT_POLL_INTERVAL, Duration.ZERO);
    }

    public JsonlTailIngester(String captureId, Path eventsPath, CaptureStore store,
                             Consumer<List<ScreeEvent>> onBatch,
                             Consumer<AnalyzedCapture> onComplete,
                             int maxBatchSize, Duration pollInterval, Duration unusedBatchFlushInterval) {
        this.captureId = Objects.requireNonNull(captureId, "captureId");
        this.eventsPath = Objects.requireNonNull(eventsPath, "eventsPath").toAbsolutePath();
        this.store = Objects.requireNonNull(store, "store");
        this.onBatch = onBatch == null ? ignored -> {} : onBatch;
        this.onComplete = onComplete == null ? ignored -> {} : onComplete;
        this.maxBatchSize = Math.max(1, maxBatchSize);
        this.pollInterval = Objects.requireNonNull(pollInterval, "pollInterval");

        Optional<IngestCheckpoint> checkpoint = store.findCheckpoint(captureId);
        if (checkpoint.isPresent()) {
            this.fileOffset = checkpoint.get().byteOffset();
            this.committedOffset = checkpoint.get().byteOffset();
            this.lastEventId = checkpoint.get().lastEventId();
        }
        if (this.fileOffset == 0L) {
            this.liveAccumulator = CaptureAnalyzer.newAccumulator();
        }
    }

    public void start() {
        if (running.compareAndSet(false, true)) {
            tailThread = Thread.ofPlatform().daemon().name("scree-tail-" + captureId).start(this::runLoop);
        }
    }

    /** Performs one serialized tail pass. Returns true when CAPTURE_END has been ingested and finalized. */
    public boolean pollOnce() throws IOException {
        synchronized (pollLock) {
            if (finalized.get() || !Files.exists(eventsPath)) {
                return finalized.get();
            }
            List<ScreeEvent> pending = new ArrayList<>();
            boolean sawEnd = false;
            ByteBuffer chunk = ByteBuffer.allocate(16 * 1024);

            try (FileChannel channel = FileChannel.open(eventsPath, StandardOpenOption.READ)) {
                long size = channel.size();
                if (size <= fileOffset) {
                    return false;
                }
                channel.position(fileOffset);
                while (channel.read(chunk) > 0) {
                    chunk.flip();
                    while (chunk.hasRemaining()) {
                        byte b = chunk.get();
                        fileOffset++;
                        if (b == '\n') {
                            byte[] lineBytes = partialBuffer.toByteArray();
                            partialBuffer.reset();
                            int len = lineBytes.length;
                            if (len > 0 && lineBytes[len - 1] == '\r') {
                                len--;
                            }
                            if (len == 0) {
                                committedOffset = fileOffset;
                                continue;
                            }
                            String line = new String(lineBytes, 0, len, StandardCharsets.UTF_8);
                            ScreeEvent event;
                            try {
                                event = JsonlEventParser.parseLine(line);
                            } catch (RuntimeException parseErr) {
                                logErrorRateLimited("Skipping unparseable JSONL line in " + captureId + ": " + parseErr.getMessage());
                                committedOffset = fileOffset;
                                continue;
                            }
                            if (event instanceof CaptureStartEvent startEvent) {
                                store.upsertCaptureStart(startEvent, eventsPath);
                            }
                            if (liveAccumulator != null) {
                                liveAccumulator.accept(event);
                            }
                            pending.add(event);
                            lastEventId = Math.max(lastEventId, event.eventId());
                            committedOffset = fileOffset;
                            if (event instanceof CaptureEndEvent) {
                                sawEnd = true;
                            }
                            if (pending.size() >= maxBatchSize) {
                                flushPending(pending);
                            }
                        } else {
                            if (partialBuffer.size() >= MAX_LINE_BYTES) {
                                logErrorRateLimited("Discarding oversized JSONL line (> " + MAX_LINE_BYTES + " bytes) in " + captureId);
                                partialBuffer.reset();
                                committedOffset = fileOffset;
                            } else {
                                partialBuffer.write(b);
                            }
                        }
                    }
                    chunk.clear();
                }
            } catch (IOException ioFailure) {
                if (!pending.isEmpty()) {
                    flushPending(pending);
                } else {
                    fileOffset = committedOffset;
                    partialBuffer.reset();
                }
                throw ioFailure;
            }

            if (!pending.isEmpty()) {
                flushPending(pending);
            }

            if (sawEnd && finalized.compareAndSet(false, true)) {
                AnalyzedCapture analyzed;
                if (liveAccumulator != null) {
                    analyzed = liveAccumulator.finish();
                    liveAccumulator = null;
                    finalizedFromStream = true;
                } else {
                    analyzed = CaptureAnalyzer.analyzeFile(eventsPath);
                }
                store.finalizeCapture(captureId, analyzed, committedOffset, lastEventId);
                onComplete.accept(analyzed);
                running.set(false);
                finalizedLatch.countDown();
                return true;
            }
            return false;
        }
    }

    /** Waits for CAPTURE_END ingestion/finalization without racing pollOnce() on another thread. */
    public boolean awaitFinalized(Duration timeout) {
        if (finalized.get()) {
            return true;
        }
        if (tailThread == null || !tailThread.isAlive()) {
            try {
                return pollOnce();
            } catch (IOException | RuntimeException e) {
                logErrorRateLimited("Final poll failed for " + captureId + ": " + e.getMessage());
                return finalized.get();
            }
        }
        try {
            return finalizedLatch.await(Math.max(100L, timeout.toMillis()), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return finalized.get();
        }
    }

    private void flushPending(List<ScreeEvent> pending) {
        if (pending.isEmpty()) {
            return;
        }
        List<ScreeEvent> batch = List.copyOf(pending);
        pending.clear();
        store.saveIngestBatch(captureId, batch, committedOffset, lastEventId);
        onBatch.accept(batch);
    }

    private void runLoop() {
        while (running.get() && !finalized.get()) {
            try {
                if (pollOnce()) {
                    return;
                }
                Thread.sleep(Math.max(10L, pollInterval.toMillis()));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException | RuntimeException err) {
                logErrorRateLimited("Tail poll error for " + captureId + ": " + err.getMessage());
                try {
                    Thread.sleep(Math.max(25L, pollInterval.toMillis()));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void logErrorRateLimited(String message) {
        long now = System.currentTimeMillis();
        if (now - lastErrorLogWallMs >= 5_000L) {
            lastErrorLogWallMs = now;
            System.err.println("[scree-tail] " + message);
        }
    }

    public long committedOffset() {
        synchronized (pollLock) {
            return committedOffset;
        }
    }

    public long lastEventId() {
        synchronized (pollLock) {
            return lastEventId;
        }
    }

    public boolean isFinalized() {
        return finalized.get();
    }

    boolean wasFinalizedFromStream() {
        synchronized (pollLock) {
            return finalizedFromStream;
        }
    }

    @Override
    public void close() {
        running.set(false);
        Thread thread = tailThread;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(2_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
