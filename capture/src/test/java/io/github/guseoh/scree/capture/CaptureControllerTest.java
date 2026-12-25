package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CaptureControllerTest {
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path temp;

    @Test
    void supportsMultipleStartStopCyclesAndWritesMetaJson() throws Exception {
        try (CaptureController controller = new CaptureController(
                temp, "test-app", "hikari-main", 10,
                () -> new CaptureController.PoolMetrics(2, 1), Duration.ofSeconds(3))) {
            assertNull(controller.current());
            assertEquals("IDLE", controller.status().state());
            assertThrows(CaptureController.NoActiveCaptureException.class, controller::stop);

            CaptureController.StartResult first = controller.start(new CaptureController.StartRequest(
                    "run-one", List.of("k6", "before"), null, 128, SqlFingerprintMode.NORMALIZED,
                    new CaptureController.LockPollingConfig(true, 50)));
            assertEquals("CAPTURING", first.state());
            assertNotNull(controller.current());
            assertEquals(2, controller.status().activeConnections());
            assertEquals(1, controller.status().pendingThreads());
            assertThrows(CaptureController.CaptureAlreadyRunningException.class,
                    () -> controller.start(new CaptureController.StartRequest(
                            "duplicate", List.of(), null, 128, SqlFingerprintMode.NORMALIZED, null)));

            CaptureController.StopResult stoppedFirst = controller.stop();
            assertEquals(first.captureId(), stoppedFirst.captureId());
            assertEquals("COMPLETE", stoppedFirst.completeness());
            assertNull(controller.current());
            assertEquals("IDLE", controller.status().state());

            Path metaPath = Path.of(first.eventsPath()).resolveSibling("meta.json");
            assertTrue(Files.exists(metaPath));
            JsonNode meta = JSON.readTree(Files.readString(metaPath));
            assertEquals(2, meta.path("schemaVersion").asInt());
            assertEquals(first.captureId(), meta.path("captureId").asString());
            assertEquals("run-one", meta.path("label").asString());
            assertEquals("COMPLETE", meta.path("completeness").asString());
            assertEquals("hikari-main", meta.path("poolName").asString());
            assertEquals(10, meta.path("maxPoolSize").asInt());

            CaptureController.StartResult second = controller.start(new CaptureController.StartRequest(
                    "run-two", List.of("after"), null, 128, SqlFingerprintMode.HASH_ONLY, null));
            assertNotEquals(first.captureId(), second.captureId());
            CaptureController.StopResult stoppedSecond = controller.stop();
            assertEquals("COMPLETE", stoppedSecond.completeness());
        }
    }

    @Test
    void autoStopsWhenDurationElapses() throws Exception {
        try (CaptureController controller = new CaptureController(
                temp, "test-app", "hikari-main", 4, CaptureController.PoolMetricsSupplier.NONE, Duration.ofSeconds(3))) {
            CaptureController.StartResult started = controller.start(new CaptureController.StartRequest(
                    "timed-run", List.of(), 1, 64, SqlFingerprintMode.OFF, null));
            long deadline = System.currentTimeMillis() + 4_000L;
            while ((controller.current() != null || !"IDLE".equals(controller.status().state()))
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            assertNull(controller.current());
            assertEquals("IDLE", controller.status().state());
            assertNotNull(controller.lastCompleted());
            assertEquals(started.captureId(), controller.lastCompleted().captureId());
        }
    }

    @Test
    void invalidStartRequestLeavesControllerIdleAndStartAfterCloseThrows() throws Exception {
        CaptureController controller = new CaptureController(
                temp, "test-app", "hikari-main", 4, CaptureController.PoolMetricsSupplier.NONE);
        try {
            assertThrows(IllegalArgumentException.class, () -> controller.start(new CaptureController.StartRequest(
                    "bad-duration", List.of(), 0, 64, SqlFingerprintMode.NORMALIZED, null)));
            assertEquals("IDLE", controller.status().state());
            assertThrows(IllegalArgumentException.class, () -> controller.start(new CaptureController.StartRequest(
                    "bad-cap", List.of(), null, -1, SqlFingerprintMode.NORMALIZED, null)));
            assertEquals("IDLE", controller.status().state());
        } finally {
            controller.close();
        }
        assertThrows(IllegalStateException.class, () -> controller.start(new CaptureController.StartRequest(
                "after-close", List.of(), 5, 64, SqlFingerprintMode.NORMALIZED, null)));
    }
}
