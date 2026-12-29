package io.github.guseoh.scree.starter;

import com.zaxxer.hikari.HikariDataSource;
import io.github.guseoh.scree.analyzer.RuntimeEvidence;
import io.github.guseoh.scree.capture.CaptureExternalIo;
import io.github.guseoh.scree.capture.CaptureSession;
import io.github.guseoh.scree.capture.InstrumentedDataSource;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeEvidenceTest {
    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void matchesRecordingAndCountsAdvancesWithoutValues(@TempDir Path dir) throws Exception {
        Path events = dir.resolve("events.jsonl");
        Path recording = dir.resolve("capture.jfr");
        String old = System.setProperty("scree.resultSet", "true");
        try (var jfr = new Recording(); var pool = new HikariDataSource()) {
            pool.setJdbcUrl("jdbc:h2:mem:runtime");
            jfr.enable("jdk.ThreadSleep").withThreshold(Duration.ZERO);
            jfr.enable("scree.CaptureClock");
            jfr.start();
            try (var capture = CaptureSession.open(events, 256, Duration.ofSeconds(5));
                 var conn = new InstrumentedDataSource(pool, "pool", capture).getConnection();
                 var stmt = conn.prepareStatement("SELECT ?")) {
                stmt.setString(1, "private-column");
                var rows = stmt.executeQuery();
                try (rows) {
                    assertSame(stmt, rows.getStatement());
                    assertNotNull(stmt.getResultSet());
                    assertTrue(rows.next());
                    assertEquals("private-column", rows.getString(1));
                    assertFalse(rows.next());
                }
                assertThrows(SQLException.class, rows::next);
                assertEquals("ok", CaptureExternalIo.observe(capture, CaptureExternalIo.Kind.REDIS, () -> {
                    Thread.sleep(30);
                    return "ok";
                }));
                var error = new IOException("private-key");
                assertSame(error, assertThrows(IOException.class, () ->
                        CaptureExternalIo.observe(capture, CaptureExternalIo.Kind.GRPC, () -> { throw error; })));
            }
            jfr.stop();
            jfr.dump(recording);
            System.clearProperty("scree.resultSet");
            Path other = dir.resolve("other.jsonl");
            try (var capture = CaptureSession.open(other, 256, Duration.ofSeconds(5));
                 var conn = new InstrumentedDataSource(pool, "pool", capture).getConnection();
                 var stmt = conn.createStatement();
                 var rows = stmt.executeQuery("SELECT 1")) {
                assertTrue(rows.next());
            }
            assertThrows(IllegalArgumentException.class, () -> RuntimeEvidence.analyze(other, recording));
            assertEquals(0, RuntimeEvidence.analyze(other, null).leases().getFirst().nextCalls());
        } finally {
            if (old == null) System.clearProperty("scree.resultSet");
            else System.setProperty("scree.resultSet", old);
        }
        var data = RuntimeEvidence.analyze(events, recording);
        assertTrue(data.matchedRecording());
        var lease = data.leases().getFirst();
        assertEquals(3, lease.nextCalls());
        assertEquals(1, lease.rows());
        assertEquals(1, lease.nextFailures());
        assertTrue(lease.jfrOverlapNanos().getOrDefault("jdk.ThreadSleep", 0L) > 0, lease::toString);
        assertTrue(lease.externalIoNanos().getOrDefault("REDIS", 0L) > 0);
        assertFalse(Files.readString(events).contains("private-"));
    }
}
