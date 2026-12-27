package io.github.guseoh.scree.server.stream;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.HttpRequestEvent;
import io.github.guseoh.scree.core.event.JdbcCommitEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.LeaseAcquireEvent;
import io.github.guseoh.scree.core.event.LeaseReleaseEvent;
import io.github.guseoh.scree.core.event.LockPollSampleEvent;
import io.github.guseoh.scree.core.event.LockWaitObservedEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.server.store.SqliteCaptureStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class LiveTickAggregatorTest {
    private static final long MS = 1_000_000L;
    private static final JsonMapper JSON = new JsonMapper();

    @TempDir Path temp;

    @Test
    void alertsWhenOneRequestRepeatsSqlAcrossShortLeases() throws Exception {
        try (SqliteCaptureStore store = new SqliteCaptureStore(temp.resolve("request.db"));
             LiveStreamHub hub = new LiveStreamHub(store)) {
            store.initialize();
            List<String> received = new CopyOnWriteArrayList<>();
            hub.registerConnection("cap-req", received::add, () -> {});
            try (LiveTickAggregator agg = new LiveTickAggregator("cap-req", hub, Duration.ofSeconds(10))) {
                List<ScreeEvent> events = new ArrayList<>();
                long eid = 0;
                events.add(new CaptureStartEvent(2, "cap-req", ++eid, "CAPTURE_START", 0, 0, 0,
                        "live-request", List.of(), "2026-12-25T00:00:00Z", "25", "0.1.0",
                        "HikariPool-1", 10, "NORMALIZED", 50, 4096, 5000));
                for (long lease = 1; lease <= 6; lease++) {
                    long at = lease * 20 * MS;
                    events.add(new LeaseAcquireEvent(2, "cap-req", ++eid, "LEASE_ACQUIRE", at, at + MS, MS,
                            1L, 7L, null, "HikariPool-1", lease, lease, "SUCCESS", "AVAILABLE", 42L, null));
                    events.add(new JdbcExecuteEvent(2, "cap-req", ++eid, "JDBC_EXECUTE", at + 2 * MS, at + 3 * MS, MS,
                            1L, 7L, null, "HikariPool-1", lease, "executeQuery", 7L, null,
                            "fp-spread", "SELECT 1", "SELECT", "SUCCESS", null));
                    events.add(new LeaseReleaseEvent(2, "cap-req", ++eid, "LEASE_RELEASE", at + 4 * MS, at + 5 * MS, MS,
                            1L, 7L, null, "HikariPool-1", lease, "close", 7L, null, "SUCCESS", null));
                }
                events.add(new HttpRequestEvent(2, "cap-req", ++eid, "HTTP_REQUEST", 0, 150 * MS, 150 * MS,
                        1L, 7L, null, "GET", "/api/orders", 200, "SUCCESS", null));
                agg.onBatch(events);
                agg.flushNow();
                long deadline = System.currentTimeMillis() + 3_000L;
                while (received.stream().filter(s -> s.contains("\"ALERT\"")).count() < 2 && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20);
                }
            }
            List<JsonNode> alerts = received.stream().map(JSON::readTree)
                    .filter(f -> "ALERT".equals(f.get("type").asString())).toList();
            assertEquals(List.of("N_PLUS_ONE_DETECTED", "REPEATED_ACQUIRE"),
                    alerts.stream().map(a -> a.get("code").asString()).toList(), alerts::toString);
            assertTrue(alerts.getLast().get("message").asString().contains("GET /api/orders borrowed a connection 6 times"));
            assertTrue(alerts.getFirst().get("message").asString().contains("Request #7"));
        }
    }

    @Test
    void aggregatesLiveTicksAlertsAndCompletesWithMonotonicSeq() throws Exception {
        try (SqliteCaptureStore store = new SqliteCaptureStore(temp.resolve("stream.db"));
             LiveStreamHub hub = new LiveStreamHub(store)) {
            store.initialize();
            List<String> received = new CopyOnWriteArrayList<>();
            hub.registerConnection("cap-live", received::add, () -> {});

            try (LiveTickAggregator agg = new LiveTickAggregator("cap-live", hub, Duration.ofSeconds(10))) {
                List<ScreeEvent> events = new ArrayList<>();
                long eid = 0;
                events.add(new CaptureStartEvent(2, "cap-live", ++eid, "CAPTURE_START", 0, 0, 0,
                        "live-demo", List.of("test"), "2026-12-25T00:00:00Z", "25", "0.1.0",
                        "HikariPool-1", 10, "NORMALIZED", 50, 4096, 5000));
                events.add(new LeaseAcquireEvent(2, "cap-live", ++eid, "LEASE_ACQUIRE", 1 * MS, 4 * MS, 3 * MS,
                        1L, 1L, 10L, "HikariPool-1", 1L, 1L, "SUCCESS", "AVAILABLE", 42L, null));
                long cursor = 5 * MS;
                for (int i = 0; i < 6; i++) {
                    events.add(new JdbcExecuteEvent(2, "cap-live", ++eid, "JDBC_EXECUTE", cursor, cursor + 3 * MS, 3 * MS,
                            1L, 1L, 10L, "HikariPool-1", 1L, "executeQuery", 1L, 10L,
                            "fp-nplus1", "SELECT * FROM items WHERE order_id = ?", "SELECT", "SUCCESS", null));
                    cursor += 4 * MS;
                }
                events.add(new LockPollSampleEvent(2, "cap-live", ++eid, "LOCK_POLL_SAMPLE", 6 * MS, 7 * MS, MS,
                        1L, 5, "SUCCESS", null));
                for (int i = 0; i < 5; i++) {
                    events.add(new LockWaitObservedEvent(2, "cap-live", ++eid, "LOCK_WAIT_OBSERVED", 6 * MS, 7 * MS, MS,
                            1L, 42L, 99L, 101L, 102L, "tw", "tb", "shop", "inventory", "PRIMARY", "RECORD", "X", "WAITING"));
                }
                events.add(new JdbcCommitEvent(2, "cap-live", ++eid, "JDBC_COMMIT", cursor, cursor + 2 * MS, 2 * MS,
                        1L, 1L, 10L, "HikariPool-1", 1L, "commit", 1L, 10L, "SUCCESS", null));
                cursor += 3 * MS;
                events.add(new LeaseReleaseEvent(2, "cap-live", ++eid, "LEASE_RELEASE", cursor, cursor + 1 * MS, MS,
                        1L, 1L, null, "HikariPool-1", 1L, "close", 1L, 10L, "SUCCESS", null));
                events.add(new HttpRequestEvent(2, "cap-live", ++eid, "HTTP_REQUEST", 0, cursor + 2 * MS, cursor + 2 * MS,
                        1L, 1L, null, "GET", "/api/orders", 200, "SUCCESS", null));
                events.add(new CaptureEndEvent(2, "cap-live", ++eid, "CAPTURE_END", cursor + 2 * MS, cursor + 3 * MS, MS,
                        "INCOMPLETE", eid - 1, eid - 1, 3, 0, 0, 0, false, false));

                agg.onBatch(events);
                agg.flushNow();

                AnalyzedCapture analyzed = CaptureAnalyzer.analyze(events, 5);
                agg.onComplete(analyzed);

                // Wait for virtual sender thread to deliver through CAPTURE_COMPLETED.
                long deadline = System.currentTimeMillis() + 3_000L;
                while (received.stream().noneMatch(s -> s.contains("CAPTURE_COMPLETED"))
                        && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20);
                }

                List<JsonNode> frames = received.stream().map(JSON::readTree).toList();
                assertTrue(frames.stream().anyMatch(f -> "LIVE_TICK".equals(f.get("type").asString())));
                assertTrue(frames.stream().anyMatch(f -> "ALERT".equals(f.get("type").asString())
                        && "N_PLUS_ONE_DETECTED".equals(f.get("code").asString())));
                assertTrue(frames.stream().anyMatch(f -> "ALERT".equals(f.get("type").asString())
                        && "LOCK_SPIKE".equals(f.get("code").asString())));
                assertTrue(frames.stream().anyMatch(f -> "ALERT".equals(f.get("type").asString())
                        && "EVENT_DROPPED".equals(f.get("code").asString())));
                assertTrue(frames.stream().anyMatch(f -> "CAPTURE_COMPLETED".equals(f.get("type").asString())
                        && "INCOMPLETE".equals(f.get("completeness").asString())));

                long prevSeq = 0;
                for (JsonNode f : frames) {
                    long seq = f.get("seq").asLong();
                    assertTrue(seq > prevSeq, "seq must strictly increase: prev=" + prevSeq + " cur=" + seq);
                    prevSeq = seq;
                }
            }
        }
    }

    @Test
    void slowConsumerDropsOldLiveTicksWithoutBlockingFastConsumerOrDroppingCompletion() throws Exception {
        try (SqliteCaptureStore store = new SqliteCaptureStore(temp.resolve("bp.db"));
             LiveStreamHub hub = new LiveStreamHub(store, 4)) {
            store.initialize();

            CountDownLatch releaseSlow = new CountDownLatch(1);
            CountDownLatch slowStarted = new CountDownLatch(1);
            List<String> slowReceived = new CopyOnWriteArrayList<>();
            List<String> fastReceived = new CopyOnWriteArrayList<>();

            hub.registerConnection("cap-bp", json -> {
                slowStarted.countDown();
                try {
                    releaseSlow.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                slowReceived.add(json);
            }, () -> {});
            hub.registerConnection("cap-bp", fastReceived::add, () -> {});

            hub.broadcast("cap-bp", "LIVE_TICK", "{\"type\":\"LIVE_TICK\",\"seq\":1}");
            assertTrue(slowStarted.await(2, TimeUnit.SECONDS));

            for (int seq = 2; seq <= 20; seq++) {
                hub.broadcast("cap-bp", "LIVE_TICK", "{\"type\":\"LIVE_TICK\",\"seq\":" + seq + "}");
                // Give the fast consumer virtual thread a chance to drain while the slow consumer stays blocked.
                Thread.yield();
            }
            hub.broadcast("cap-bp", "CAPTURE_COMPLETED", "{\"type\":\"CAPTURE_COMPLETED\",\"seq\":21}");

            long fastDeadline = System.currentTimeMillis() + 2_000L;
            while (fastReceived.stream().noneMatch(s -> s.contains("CAPTURE_COMPLETED"))
                    && System.currentTimeMillis() < fastDeadline) {
                Thread.sleep(10);
            }
            assertTrue(fastReceived.stream().anyMatch(s -> s.contains("CAPTURE_COMPLETED")),
                    "Fast consumer must receive CAPTURE_COMPLETED while slow consumer is still blocked");
            assertTrue(slowReceived.isEmpty(), "Slow consumer should still be blocked when fast consumer finishes");
            assertTrue(hub.droppedTickCount() > 0, "Slow consumer queue must evict older LIVE_TICK frames");

            releaseSlow.countDown();
            long slowDeadline = System.currentTimeMillis() + 2_000L;
            while (slowReceived.stream().noneMatch(s -> s.contains("CAPTURE_COMPLETED"))
                    && System.currentTimeMillis() < slowDeadline) {
                Thread.sleep(10);
            }
            assertTrue(slowReceived.stream().anyMatch(s -> s.contains("CAPTURE_COMPLETED")),
                    "CAPTURE_COMPLETED control frame must be preserved even when queue overflowed");
        }
    }
}
