package io.github.guseoh.scree.server.ingest;

import io.github.guseoh.scree.capture.CaptureConfig;
import io.github.guseoh.scree.capture.CaptureSession;
import io.github.guseoh.scree.capture.InstrumentedDataSource;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import io.github.guseoh.scree.server.store.SqliteCaptureStore;
import io.github.guseoh.scree.server.store.StoreModels.CaptureSummaryView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class JsonlTailIngesterTest {
    @TempDir Path temp;

    @Test
    void handlesPartialUtf8MultibyteLinesAndCheckpointRestartIdempotently() throws Exception {
        Path dbPath = temp.resolve("scree.db");
        Path eventsPath = temp.resolve("events.jsonl");

        String startLine = """
                {"schemaVersion":2,"captureId":"kor-1","eventId":1,"type":"CAPTURE_START","startOffsetNanos":0,"endOffsetNanos":0,"durationNanos":0,"label":"체크아웃-부하","tags":["한글태그"],"utcAnchor":"2026-12-25T00:00:00Z","sqlFingerprintMode":"NORMALIZED"}
                """;
        String execLine = """
                {"schemaVersion":2,"captureId":"kor-1","eventId":2,"type":"JDBC_EXECUTE","startOffsetNanos":100,"endOffsetNanos":200,"durationNanos":100,"leaseId":1,"jdbcMethod":"executeQuery","sqlFingerprint":"0123456789abcdef","sqlTemplate":"SELECT 1","sqlKind":"SELECT","outcome":"SUCCESS"}
                """;
        String endLine = """
                {"schemaVersion":2,"captureId":"kor-1","eventId":3,"type":"CAPTURE_END","startOffsetNanos":300,"endOffsetNanos":400,"durationNanos":100,"status":"COMPLETE","observed":1,"written":1,"dropped":0,"unwritten":0,"openLeases":0,"inFlight":0,"writerFailed":false,"drainTimedOut":false}
                """;

        byte[] startBytes = startLine.getBytes(StandardCharsets.UTF_8);
        // Split right inside the multibyte Korean label!
        int splitPoint = startBytes.length / 2 + 1;

        try (SqliteCaptureStore store = new SqliteCaptureStore(dbPath)) {
            store.initialize();
            List<ScreeEvent> observedBatches = new ArrayList<>();

            try (JsonlTailIngester first = new JsonlTailIngester("kor-1", eventsPath, store,
                    observedBatches::addAll, null)) {
                try (OutputStream out = Files.newOutputStream(eventsPath, StandardOpenOption.CREATE_NEW)) {
                    out.write(Arrays.copyOfRange(startBytes, 0, splitPoint));
                    out.flush();
                }
                assertFalse(first.pollOnce());
                assertEquals(0L, first.committedOffset());
                assertTrue(observedBatches.isEmpty());

                try (OutputStream out = Files.newOutputStream(eventsPath, StandardOpenOption.APPEND)) {
                    out.write(Arrays.copyOfRange(startBytes, splitPoint, startBytes.length));
                    out.write(execLine.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                assertFalse(first.pollOnce());
                assertEquals(2, observedBatches.size());
                assertEquals("체크아웃-부하", store.findCapture("kor-1").orElseThrow().label());
            }

            // Simulate server restart: new ingester resumes strictly from SQLite checkpoint
            long savedOffset = store.findCheckpoint("kor-1").orElseThrow().byteOffset();
            assertEquals(startBytes.length + execLine.getBytes(StandardCharsets.UTF_8).length, savedOffset);

            try (OutputStream out = Files.newOutputStream(eventsPath, StandardOpenOption.APPEND)) {
                out.write(endLine.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            try (JsonlTailIngester resumed = new JsonlTailIngester("kor-1", eventsPath, store, null, null)) {
                assertTrue(resumed.pollOnce());
                assertTrue(resumed.isFinalized());
                assertFalse(resumed.wasFinalizedFromStream(), "Resumed mid-file ingester should stream-analyze from disk");
            }

            CaptureSummaryView summary = store.findCapture("kor-1").orElseThrow();
            assertEquals("COMPLETED", summary.status());
            assertEquals("COMPLETE", summary.completeness());
            assertEquals("체크아웃-부하", summary.label());
            assertEquals(List.of("한글태그"), summary.tags());
        }
    }

    @Test
    void streamsEndToEndFromRealCaptureSessionThroughTailIngesterIntoSqlite() throws Exception {
        Path dbPath = temp.resolve("e2e.db");
        Path eventsPath = temp.resolve("e2e-events.jsonl");
        CaptureConfig config = new CaptureConfig(
                "e2e-run", List.of("phase2"), 512, Duration.ofSeconds(3),
                Duration.ofMillis(50), 64, SqlFingerprintMode.NORMALIZED, "test-pool", 4, null);

        String captureId;
        try (SqliteCaptureStore store = new SqliteCaptureStore(dbPath)) {
            store.initialize();
            CaptureSession session = CaptureSession.open(eventsPath, config);
            captureId = session.captureId();
            List<ScreeEvent> streamed = new ArrayList<>();

            try (JsonlTailIngester ingester = new JsonlTailIngester(captureId, eventsPath, store,
                    streamed::addAll, null, 100, Duration.ofMillis(20), Duration.ofMillis(50))) {
                ingester.start();
                InstrumentedDataSource ds = new InstrumentedDataSource(stubDataSource(), "test-pool", session);
                try (Connection conn = ds.getConnection();
                     PreparedStatement ps = conn.prepareStatement("SELECT * FROM items WHERE id = 42")) {
                    ps.executeQuery();
                    conn.commit();
                }
                session.close();
                long deadline = System.currentTimeMillis() + 5_000L;
                while (!ingester.isFinalized() && System.currentTimeMillis() < deadline) {
                    Thread.sleep(25);
                }
                assertTrue(ingester.isFinalized(), "Ingester should finalize after CAPTURE_END");
                assertTrue(ingester.wasFinalizedFromStream(), "Fresh live capture should finalize from streaming accumulator without disk re-read");
            }

            var overview = store.findOverview(captureId).orElseThrow();
            assertEquals("COMPLETE", overview.completeness());
            assertEquals(1, overview.totalLeases());
            assertEquals(1, store.findSqlHotspots(captureId, "totalTime", 5).size());
            assertEquals("SELECT * FROM items WHERE id = ?",
                    store.findSqlHotspots(captureId, "totalTime", 5).getFirst().sqlTemplate());
            var detail = store.findLeaseDetail(captureId, 2L).orElseThrow();
            assertEquals(detail.durationNanos(), detail.slices().stream().mapToLong(s -> s.durationNanos()).sum());
            assertFalse(streamed.isEmpty());
        }
    }

    private static DataSource stubDataSource() {
        AtomicInteger ids = new AtomicInteger();
        return new DataSource() {
            @Override
            public Connection getConnection() {
                PreparedStatement ps = (PreparedStatement) Proxy.newProxyInstance(
                        PreparedStatement.class.getClassLoader(),
                        new Class<?>[]{PreparedStatement.class},
                        (p, m, a) -> switch (m.getName()) {
                            case "executeQuery" -> null;
                            case "close" -> null;
                            default -> null;
                        });
                return (Connection) Proxy.newProxyInstance(
                        Connection.class.getClassLoader(),
                        new Class<?>[]{Connection.class},
                        (p, m, a) -> switch (m.getName()) {
                            case "unwrap" -> throw new SQLException("not mysql");
                            case "prepareStatement" -> ps;
                            case "commit", "close" -> null;
                            case "hashCode" -> ids.incrementAndGet();
                            default -> null;
                        });
            }

            @Override public Connection getConnection(String u, String p) { return getConnection(); }
            @Override public PrintWriter getLogWriter() { return null; }
            @Override public void setLogWriter(PrintWriter out) {}
            @Override public void setLoginTimeout(int seconds) {}
            @Override public int getLoginTimeout() { return 0; }
            @Override public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
            @Override public <T> T unwrap(Class<T> iface) throws SQLException { throw new SQLException(); }
            @Override public boolean isWrapperFor(Class<?> iface) { return false; }
        };
    }
}
