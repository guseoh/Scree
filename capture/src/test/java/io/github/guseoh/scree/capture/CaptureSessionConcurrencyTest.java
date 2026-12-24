package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.StringWriter;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class CaptureSessionConcurrencyTest {
    private static final JsonMapper JSON = new JsonMapper();

    @Test
    void concurrentProducersMaintainExactAccountingWithoutGlobalLock() throws Exception {
        StringWriter output = new StringWriter();
        int threads = 16;
        int opsPerThread = 200;
        CaptureConfig config = new CaptureConfig(
                "concurrency-test", List.of("stress"), 256, Duration.ofSeconds(5),
                Duration.ofMillis(20), 64, SqlFingerprintMode.NORMALIZED, "test-pool", 10, null);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);

        try (CaptureSession session = new CaptureSession(output, config);
             ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int t = 0; t < threads; t++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        for (int i = 0; i < opsPerThread; i++) {
                            CaptureSession.Observation call = session.begin();
                            if (call == null) {
                                break;
                            }
                            long end = session.now();
                            session.record(call, new JdbcExecuteEvent(
                                    ScreeEvent.SCHEMA_VERSION, session.captureId(), session.nextEventId(),
                                    "JDBC_EXECUTE", call.start(), end, end - call.start(),
                                    call.threadId(), null, null, "test-pool", i, "executeQuery",
                                    null, null, "0123456789abcdef", "SELECT 1", "SELECT", "SUCCESS", null
                            ), 0);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertTrue(done.await(10, TimeUnit.SECONDS));
        }

        List<JsonNode> events = output.toString().lines().map(JSON::readTree).toList();
        JsonNode header = events.getFirst();
        JsonNode footer = events.getLast();
        assertEquals("CAPTURE_START", header.path("type").asString());
        assertEquals(2, header.path("schemaVersion").asInt());
        assertEquals("CAPTURE_END", footer.path("type").asString());
        assertEquals(threads * opsPerThread, footer.path("observed").asLong());
        assertEquals(footer.path("observed").asLong(),
                footer.path("written").asLong() + footer.path("dropped").asLong() + footer.path("unwritten").asLong());
        assertEquals(events.size() - 2, footer.path("written").asLong());
        assertEquals(0, footer.path("unwritten").asLong());
        assertEquals(0, footer.path("inFlight").asLong());
        assertFalse(footer.path("writerFailed").asBoolean());
        assertFalse(footer.path("drainTimedOut").asBoolean());
    }
}
