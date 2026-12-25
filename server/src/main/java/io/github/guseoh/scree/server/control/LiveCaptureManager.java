package io.github.guseoh.scree.server.control;

import io.github.guseoh.scree.server.control.TargetControlClient.ProxyResponse;
import io.github.guseoh.scree.server.ingest.JsonlTailIngester;
import io.github.guseoh.scree.server.store.CaptureStore;
import io.github.guseoh.scree.server.stream.LiveStreamHub;
import io.github.guseoh.scree.server.stream.LiveTickAggregator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Coordinates target control proxy calls with live JsonlTailIngester and LiveTickAggregator
 * lifecycles, and discovers existing completed captures on server startup.
 */
public final class LiveCaptureManager implements AutoCloseable {
    private static final JsonMapper JSON = new JsonMapper();

    private final CaptureStore store;
    private final TargetControlClient targetClient;
    private final LiveStreamHub liveStreamHub;
    private final Path capturesDir;
    private final Duration tickInterval;
    private final ConcurrentHashMap<String, ActiveTail> activeTails = new ConcurrentHashMap<>();

    public LiveCaptureManager(CaptureStore store, TargetControlClient targetClient,
                              LiveStreamHub liveStreamHub, Path capturesDir, Duration tickInterval) {
        this.store = Objects.requireNonNull(store, "store");
        this.targetClient = Objects.requireNonNull(targetClient, "targetClient");
        this.liveStreamHub = Objects.requireNonNull(liveStreamHub, "liveStreamHub");
        this.capturesDir = Objects.requireNonNull(capturesDir, "capturesDir").toAbsolutePath();
        this.tickInterval = tickInterval == null ? LiveTickAggregator.DEFAULT_TICK_INTERVAL : tickInterval;
    }

    public Path capturesDir() {
        return capturesDir;
    }

    /** Scans capturesDir for completed events.jsonl files not yet indexed in SQLite. */
    public int discoverExistingCaptures() {
        if (!Files.isDirectory(capturesDir)) {
            return 0;
        }
        int indexed = 0;
        try (Stream<Path> dirs = Files.list(capturesDir)) {
            for (Path dir : dirs.toList()) {
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                Path eventsPath = dir.resolve("events.jsonl");
                if (!Files.isRegularFile(eventsPath)) {
                    continue;
                }
                String captureId = dir.getFileName().toString();
                if (store.findCapture(captureId).isPresent()) {
                    continue;
                }
                try {
                    String content = Files.readString(eventsPath, StandardCharsets.UTF_8);
                    if (content.contains("\"CAPTURE_END\"")) {
                        store.reindex(captureId, eventsPath);
                        indexed++;
                    }
                } catch (IOException | RuntimeException e) {
                    System.err.println("[scree-server] Skipping unindexable capture " + captureId + ": " + e.getMessage());
                }
            }
        } catch (IOException e) {
            System.err.println("[scree-server] Failed to scan captures directory " + capturesDir + ": " + e.getMessage());
        }
        return indexed;
    }

    public ProxyResponse startCapture(String rawRequestBody) {
        ProxyResponse resp = targetClient.startCapture(rawRequestBody);
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            try {
                JsonNode root = JSON.readTree(resp.body());
                String captureId = root.hasNonNull("captureId") ? root.get("captureId").asString() : null;
                String eventsPathRaw = root.hasNonNull("eventsPath") ? root.get("eventsPath").asString() : null;
                if (captureId != null && !captureId.isBlank() && eventsPathRaw != null && !eventsPathRaw.isBlank()) {
                    startTracking(captureId, Path.of(eventsPathRaw));
                }
            } catch (RuntimeException e) {
                System.err.println("[scree-server] Started capture on target, but failed to attach tailer: " + e.getMessage());
            }
        }
        return resp;
    }

    public ProxyResponse stopCapture() {
        ProxyResponse resp = targetClient.stopCapture();
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            boolean ingested = false;
            try {
                JsonNode root = JSON.readTree(resp.body());
                String captureId = root.hasNonNull("captureId") ? root.get("captureId").asString() : null;
                if (captureId != null) {
                    ingested = awaitFinalize(captureId, Duration.ofSeconds(5));
                }
                Map<String, Object> merged = new LinkedHashMap<>();
                root.properties().forEach(entry -> merged.put(entry.getKey(), entry.getValue()));
                merged.put("ingested", ingested);
                return new ProxyResponse(resp.statusCode(), JSON.writeValueAsString(merged));
            } catch (RuntimeException e) {
                return resp;
            }
        }
        return resp;
    }

    public void startTracking(String captureId, Path eventsPath) {
        stopTracking(captureId);
        LiveTickAggregator aggregator = new LiveTickAggregator(captureId, liveStreamHub, tickInterval);
        JsonlTailIngester ingester = new JsonlTailIngester(
                captureId,
                eventsPath,
                store,
                aggregator::onBatch,
                analyzed -> {
                    aggregator.onComplete(analyzed);
                    activeTails.remove(captureId);
                },
                JsonlTailIngester.DEFAULT_MAX_BATCH_SIZE,
                Duration.ofMillis(40),
                Duration.ofMillis(120)
        );
        ActiveTail tail = new ActiveTail(captureId, ingester, aggregator);
        activeTails.put(captureId, tail);
        ingester.start();
    }

    public boolean awaitFinalize(String captureId, Duration timeout) {
        ActiveTail tail = activeTails.get(captureId);
        if (tail == null) {
            return store.findCapture(captureId).map(c -> "COMPLETED".equals(c.status())).orElse(false);
        }
        long deadline = System.currentTimeMillis() + Math.max(200L, timeout.toMillis());
        while (!tail.ingester.isFinalized() && System.currentTimeMillis() < deadline) {
            try {
                if (tail.ingester.pollOnce()) {
                    break;
                }
                Thread.sleep(25L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            } catch (IOException | RuntimeException ignored) {
                try {
                    Thread.sleep(25L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        boolean finalized = tail.ingester.isFinalized();
        if (finalized) {
            tail.close();
            activeTails.remove(captureId, tail);
        }
        return finalized;
    }

    public void stopTracking(String captureId) {
        ActiveTail tail = activeTails.remove(captureId);
        if (tail != null) {
            tail.close();
        }
    }

    public boolean isTracking(String captureId) {
        return activeTails.containsKey(captureId);
    }

    @Override
    public void close() {
        for (ActiveTail tail : activeTails.values()) {
            tail.close();
        }
        activeTails.clear();
    }

    private record ActiveTail(String captureId, JsonlTailIngester ingester, LiveTickAggregator aggregator)
            implements AutoCloseable {
        @Override
        public void close() {
            ingester.close();
            aggregator.close();
        }
    }
}
