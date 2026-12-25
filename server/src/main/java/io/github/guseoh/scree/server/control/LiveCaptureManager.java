package io.github.guseoh.scree.server.control;

import io.github.guseoh.scree.server.control.TargetControlClient.ProxyResponse;
import io.github.guseoh.scree.server.ingest.JsonlTailIngester;
import io.github.guseoh.scree.server.store.CaptureStore;
import io.github.guseoh.scree.server.stream.LiveStreamHub;
import io.github.guseoh.scree.server.stream.LiveTickAggregator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Coordinates target control proxy calls with live JsonlTailIngester and LiveTickAggregator
 * lifecycles, validates capture file boundaries, and discovers completed captures on startup.
 */
public final class LiveCaptureManager implements AutoCloseable {
    private static final int TAIL_SCAN_BYTES = 64 * 1024;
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
        this.capturesDir = canonicalize(Objects.requireNonNull(capturesDir, "capturesDir"));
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
                    if (tailContainsCaptureEnd(eventsPath)) {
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

    private static boolean tailContainsCaptureEnd(Path eventsPath) throws IOException {
        try (FileChannel ch = FileChannel.open(eventsPath, StandardOpenOption.READ)) {
            long size = ch.size();
            long pos = Math.max(0L, size - TAIL_SCAN_BYTES);
            int len = (int) (size - pos);
            if (len <= 0) {
                return false;
            }
            ByteBuffer buf = ByteBuffer.allocate(len);
            ch.position(pos);
            while (buf.hasRemaining() && ch.read(buf) > 0) {
                // read tail window
            }
            String tail = new String(buf.array(), 0, buf.position(), StandardCharsets.UTF_8);
            return tail.contains("\"CAPTURE_END\"");
        }
    }

    public ProxyResponse startCapture(String rawRequestBody) {
        ProxyResponse resp = targetClient.startCapture(rawRequestBody);
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            try {
                JsonNode root = JSON.readTree(resp.body());
                String captureId = root.hasNonNull("captureId") ? root.get("captureId").asString() : null;
                String eventsPathRaw = root.hasNonNull("eventsPath") ? root.get("eventsPath").asString() : null;
                if (captureId != null && !captureId.isBlank() && eventsPathRaw != null && !eventsPathRaw.isBlank()) {
                    Path validated = validateEventsPath(eventsPathRaw);
                    startTracking(captureId, validated);
                }
            } catch (RuntimeException e) {
                System.err.println("[scree-server] Started capture on target, but failed to attach tailer: " + e.getMessage());
            }
        }
        return resp;
    }

    /** Ensures target-supplied eventsPath resolves strictly inside capturesDir and targets events.jsonl. */
    public Path validateEventsPath(String eventsPathRaw) {
        Path root = canonicalize(capturesDir);
        Path rawNormalized = Path.of(eventsPathRaw).toAbsolutePath().normalize();
        if (!"events.jsonl".equals(rawNormalized.getFileName() != null ? rawNormalized.getFileName().toString() : null)) {
            throw new IllegalArgumentException("eventsPath must reside inside " + root + " and be named events.jsonl");
        }
        Path canonical = canonicalize(rawNormalized);
        if (!canonical.startsWith(root) || !canonical.getFileName().toString().equals("events.jsonl")) {
            throw new IllegalArgumentException("eventsPath must reside inside " + root + " and be named events.jsonl");
        }
        if (Files.exists(rawNormalized)) {
            try {
                Path realFile = rawNormalized.toRealPath();
                if (!realFile.startsWith(root)) {
                    throw new IllegalArgumentException("eventsPath escapes capturesDir via symlink");
                }
                return realFile;
            } catch (IOException e) {
                throw new IllegalArgumentException("Cannot resolve eventsPath: " + e.getMessage(), e);
            }
        }
        return canonical;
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
        AtomicReference<ActiveTail> tailRef = new AtomicReference<>();
        JsonlTailIngester ingester = new JsonlTailIngester(
                captureId,
                eventsPath,
                store,
                aggregator::onBatch,
                analyzed -> {
                    aggregator.onComplete(analyzed);
                    ActiveTail self = tailRef.get();
                    if (self != null) {
                        activeTails.remove(captureId, self);
                    }
                },
                JsonlTailIngester.DEFAULT_MAX_BATCH_SIZE,
                Duration.ofMillis(40),
                Duration.ZERO
        );
        ActiveTail tail = new ActiveTail(captureId, ingester, aggregator);
        tailRef.set(tail);
        activeTails.put(captureId, tail);
        ingester.start();
    }

    public boolean awaitFinalize(String captureId, Duration timeout) {
        ActiveTail tail = activeTails.get(captureId);
        if (tail == null) {
            return store.findCapture(captureId).map(c -> "COMPLETED".equals(c.status())).orElse(false);
        }
        boolean finalized = tail.ingester.awaitFinalized(timeout);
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

    public void updateMetaJsonIfPresent(String eventsPathRaw, String label, List<String> tags) {
        if (eventsPathRaw == null || eventsPathRaw.isBlank()) {
            return;
        }
        Path root = canonicalize(capturesDir);
        Path eventsPath = canonicalize(Path.of(eventsPathRaw));
        if (!eventsPath.startsWith(root)) {
            return;
        }
        Path parent = eventsPath.getParent();
        if (parent == null) {
            return;
        }
        Path metaPath = parent.resolve("meta.json");
        if (!Files.isRegularFile(metaPath)) {
            return;
        }
        Path tmp = null;
        try {
            JsonNode existing = JSON.readTree(Files.readString(metaPath, StandardCharsets.UTF_8));
            Map<String, Object> updated = new LinkedHashMap<>();
            existing.properties().forEach(e -> updated.put(e.getKey(), e.getValue()));
            if (label != null) {
                updated.put("label", label);
            }
            if (tags != null) {
                updated.put("tags", tags);
            }
            tmp = Files.createTempFile(parent, "meta-", ".tmp");
            Files.writeString(tmp, JSON.writeValueAsString(updated), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, metaPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicFallback) {
                // On Windows NTFS, transient sharing/move errors can fail ATOMIC_MOVE; fall back cleanly.
                Files.move(tmp, metaPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException err) {
            System.err.println("[scree-server] Failed to update meta.json at " + metaPath + ": " + err.getMessage());
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException suppressed) {
                    // Best-effort cleanup.
                }
            }
        }
    }

    public void deleteCaptureDirectorySafely(String eventsPathRaw) throws IOException {
        if (eventsPathRaw == null || eventsPathRaw.isBlank()) {
            return;
        }
        Path root = canonicalize(capturesDir);
        Path parent = canonicalize(Path.of(eventsPathRaw)).getParent();
        if (parent == null || !Files.exists(parent)) {
            return;
        }
        if (!parent.startsWith(root) || parent.equals(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(parent)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static Path canonicalize(Path path) {
        Path abs = path.toAbsolutePath().normalize();
        if (Files.exists(abs)) {
            try {
                return abs.toRealPath();
            } catch (IOException ignored) {
                return abs;
            }
        }
        Path cursor = abs;
        while (cursor != null && !Files.exists(cursor)) {
            cursor = cursor.getParent();
        }
        if (cursor != null) {
            try {
                return cursor.toRealPath().resolve(cursor.relativize(abs)).normalize();
            } catch (IOException ignored) {
                return abs;
            }
        }
        return abs;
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
