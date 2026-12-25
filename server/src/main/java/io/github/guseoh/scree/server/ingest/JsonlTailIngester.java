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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Tails an actively appended events.jsonl file by byte offset, buffering incomplete trailing lines
 * until a newline byte (0x0A) arrives so UTF-8 multibyte characters and partial JSON never break.
 */
public final class JsonlTailIngester implements AutoCloseable {
    public static final int DEFAULT_MAX_BATCH_SIZE = 500;
    public static final Duration DEFAULT_POLL_INTERVAL = Duration.ofMillis(75);
    public static final Duration DEFAULT_BATCH_FLUSH_INTERVAL = Duration.ofMillis(200);

    private final String captureId;
    private final Path eventsPath;
    private final CaptureStore store;
    private final Consumer<List<ScreeEvent>> onBatch;
    private final Consumer<AnalyzedCapture> onComplete;
    private final int maxBatchSize;
    private final Duration pollInterval;
    private final Duration batchFlushInterval;
    private final ByteArrayOutputStream partialBuffer = new ByteArrayOutputStream(1024);
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean finalized = new AtomicBoolean();

    private long fileOffset;
    private long committedOffset;
    private long lastEventId;
    private long lastBatchFlushNanos = System.nanoTime();
    private Thread tailThread;

    public JsonlTailIngester(String captureId, Path eventsPath, CaptureStore store,
                             Consumer<List<ScreeEvent>> onBatch,
                             Consumer<AnalyzedCapture> onComplete) {
        this(captureId, eventsPath, store, onBatch, onComplete,
                DEFAULT_MAX_BATCH_SIZE, DEFAULT_POLL_INTERVAL, DEFAULT_BATCH_FLUSH_INTERVAL);
    }

    public JsonlTailIngester(String captureId, Path eventsPath, CaptureStore store,
                             Consumer<List<ScreeEvent>> onBatch,
                             Consumer<AnalyzedCapture> onComplete,
                             int maxBatchSize, Duration pollInterval, Duration batchFlushInterval) {
        this.captureId = Objects.requireNonNull(captureId, "captureId");
        this.eventsPath = Objects.requireNonNull(eventsPath, "eventsPath").toAbsolutePath();
        this.store = Objects.requireNonNull(store, "store");
        this.onBatch = onBatch == null ? ignored -> {} : onBatch;
        this.onComplete = onComplete == null ? ignored -> {} : onComplete;
        this.maxBatchSize = Math.max(1, maxBatchSize);
        this.pollInterval = Objects.requireNonNull(pollInterval, "pollInterval");
        this.batchFlushInterval = Objects.requireNonNull(batchFlushInterval, "batchFlushInterval");

        Optional<IngestCheckpoint> checkpoint = store.findCheckpoint(captureId);
        if (checkpoint.isPresent()) {
            this.fileOffset = checkpoint.get().byteOffset();
            this.committedOffset = checkpoint.get().byteOffset();
            this.lastEventId = checkpoint.get().lastEventId();
        }
    }

    public void start() {
        if (running.compareAndSet(false, true)) {
            tailThread = Thread.ofPlatform().daemon().name("scree-tail-" + captureId).start(this::runLoop);
        }
    }

    /** Performs one non-blocking tail pass. Returns true when CAPTURE_END has been ingested and finalized. */
    public boolean pollOnce() throws IOException {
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
                        ScreeEvent event = JsonlEventParser.parseLine(line);
                        if (event instanceof CaptureStartEvent startEvent) {
                            store.upsertCaptureStart(startEvent, eventsPath);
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
                        partialBuffer.write(b);
                    }
                }
                chunk.clear();
            }
        }

        if (!pending.isEmpty()) {
            // Flush completed lines immediately so checkpoint and committedOffset stay aligned
            flushPending(pending);
        }

        if (sawEnd && finalized.compareAndSet(false, true)) {
            AnalyzedCapture analyzed = CaptureAnalyzer.analyzeFile(eventsPath);
            store.finalizeCapture(captureId, analyzed, committedOffset, lastEventId);
            onComplete.accept(analyzed);
            running.set(false);
            return true;
        }
        return false;
    }

    private void flushPending(List<ScreeEvent> pending) {
        if (pending.isEmpty()) {
            return;
        }
        List<ScreeEvent> batch = List.copyOf(pending);
        pending.clear();
        store.saveIngestBatch(captureId, batch, committedOffset, lastEventId);
        lastBatchFlushNanos = System.nanoTime();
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
            } catch (IOException | RuntimeException ignored) {
                try {
                    Thread.sleep(Math.max(25L, pollInterval.toMillis()));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    public long committedOffset() {
        return committedOffset;
    }

    public long lastEventId() {
        return lastEventId;
    }

    public boolean isFinalized() {
        return finalized.get();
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
