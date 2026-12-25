package io.github.guseoh.scree.server.ingest;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.server.store.SqliteCaptureStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LargeCaptureScaleTest {
    private static final int LEASE_COUNT = 25_000; // 25,000 leases * 4 events + START + END = 100,002 events

    @Test
    void streamsAndFinalizesHundredThousandEventsWithFastWindowedQueries(@TempDir Path tempDir) throws Exception {
        String cid = "scale-100k";
        Path eventsPath = tempDir.resolve("events.jsonl");

        // Write 100,002 schema-v2 JSONL events directly to disk
        long eid = 0;
        long cursor = 0;
        final long step = 100_000L; // 0.1ms
        try (BufferedWriter w = Files.newBufferedWriter(eventsPath, StandardCharsets.UTF_8)) {
            w.write("{\"schemaVersion\":2,\"captureId\":\"" + cid + "\",\"eventId\":" + (++eid)
                    + ",\"type\":\"CAPTURE_START\",\"startOffsetNanos\":0,\"endOffsetNanos\":0,\"durationNanos\":0,"
                    + "\"label\":\"scale-100k\",\"tags\":[\"scale\"],\"utcAnchor\":\"2026-12-25T00:00:00Z\","
                    + "\"javaVersion\":\"25\",\"screeVersion\":\"0.1.0\",\"poolName\":\"hikari-scale\",\"maxPoolSize\":16,"
                    + "\"sqlFingerprintMode\":\"NORMALIZED\",\"bufferCapacity\":16384,\"drainTimeoutMs\":5000}\n");

            for (int i = 1; i <= LEASE_COUNT; i++) {
                long connId = 100L + (i % 16);
                long acqStart = cursor;
                long acqEnd = acqStart + step;
                long execStart = acqEnd + step;
                long execEnd = execStart + step * 3;
                long commitStart = execEnd + step;
                long commitEnd = commitStart + step;
                long relStart = commitEnd + step;
                long relEnd = relStart + step;

                w.write("{\"schemaVersion\":2,\"captureId\":\"" + cid + "\",\"eventId\":" + (++eid)
                        + ",\"type\":\"LEASE_ACQUIRE\",\"startOffsetNanos\":" + acqStart + ",\"endOffsetNanos\":" + acqEnd
                        + ",\"durationNanos\":" + (acqEnd - acqStart) + ",\"jvmThreadId\":" + (10 + (i % 16))
                        + ",\"poolName\":\"hikari-scale\",\"acquireAttemptId\":" + i + ",\"leaseId\":" + i
                        + ",\"outcome\":\"SUCCESS\",\"mysqlSessionStatus\":\"AVAILABLE\",\"mysqlConnectionId\":" + connId + "}\n");

                w.write("{\"schemaVersion\":2,\"captureId\":\"" + cid + "\",\"eventId\":" + (++eid)
                        + ",\"type\":\"JDBC_EXECUTE\",\"startOffsetNanos\":" + execStart + ",\"endOffsetNanos\":" + execEnd
                        + ",\"durationNanos\":" + (execEnd - execStart) + ",\"jvmThreadId\":" + (10 + (i % 16))
                        + ",\"poolName\":\"hikari-scale\",\"leaseId\":" + i + ",\"jdbcMethod\":\"executeQuery\","
                        + "\"sqlFingerprint\":\"fp_scale_" + (i % 5) + "\",\"sqlTemplate\":\"SELECT id FROM items WHERE id = ?\","
                        + "\"sqlKind\":\"SELECT\",\"outcome\":\"SUCCESS\"}\n");

                w.write("{\"schemaVersion\":2,\"captureId\":\"" + cid + "\",\"eventId\":" + (++eid)
                        + ",\"type\":\"JDBC_COMMIT\",\"startOffsetNanos\":" + commitStart + ",\"endOffsetNanos\":" + commitEnd
                        + ",\"durationNanos\":" + (commitEnd - commitStart) + ",\"jvmThreadId\":" + (10 + (i % 16))
                        + ",\"poolName\":\"hikari-scale\",\"leaseId\":" + i + ",\"jdbcMethod\":\"commit\",\"outcome\":\"SUCCESS\"}\n");

                w.write("{\"schemaVersion\":2,\"captureId\":\"" + cid + "\",\"eventId\":" + (++eid)
                        + ",\"type\":\"LEASE_RELEASE\",\"startOffsetNanos\":" + relStart + ",\"endOffsetNanos\":" + relEnd
                        + ",\"durationNanos\":" + (relEnd - relStart) + ",\"jvmThreadId\":" + (10 + (i % 16))
                        + ",\"poolName\":\"hikari-scale\",\"leaseId\":" + i + ",\"jdbcMethod\":\"close\",\"outcome\":\"SUCCESS\"}\n");

                cursor += step * 2;
            }

            long finalEnd = cursor + step * 10;
            w.write("{\"schemaVersion\":2,\"captureId\":\"" + cid + "\",\"eventId\":" + (++eid)
                    + ",\"type\":\"CAPTURE_END\",\"startOffsetNanos\":" + finalEnd + ",\"endOffsetNanos\":" + (finalEnd + step)
                    + ",\"durationNanos\":" + step + ",\"status\":\"COMPLETE\",\"observed\":" + (eid - 1)
                    + ",\"written\":" + (eid - 1) + ",\"dropped\":0,\"openLeases\":0,\"writerFailed\":false,\"drainTimedOut\":false}\n");
        }
        assertEquals(100_002L, eid);

        try (SqliteCaptureStore store = new SqliteCaptureStore(tempDir.resolve("scree-scale.db"))) {
            store.initialize();
            AtomicReference<AnalyzedCapture> completed = new AtomicReference<>();

            long ingestStart = System.nanoTime();
            try (JsonlTailIngester ingester = new JsonlTailIngester(
                    cid, eventsPath, store, null, completed::set,
                    2_000, Duration.ofMillis(20), Duration.ZERO)) {
                assertTrue(ingester.pollOnce());
            }
            long ingestMs = (System.nanoTime() - ingestStart) / 1_000_000L;

            AnalyzedCapture analyzed = completed.get();
            assertNotNull(analyzed);
            assertEquals("COMPLETE", analyzed.run().completeness());
            assertEquals(LEASE_COUNT, analyzed.leases().size());

            // Windowed timeline query must stay fast and honor truncation limit
            long queryStart = System.nanoTime();
            var timeline = store.findTimeline(cid, 0L, analyzed.run().durationNanos(), null, null, false, 500).orElseThrow();
            long queryMs = (System.nanoTime() - queryStart) / 1_000_000L;
            assertTrue(timeline.truncated());
            int returnedLeases = timeline.lanes().stream().mapToInt(l -> l.leases().size()).sum();
            assertEquals(500, returnedLeases);
            assertTrue(queryMs < 5_000L, "Windowed timeline query took too long: " + queryMs + "ms (ingest=" + ingestMs + "ms)");

            // Verify exact exclusive slice invariant on a sampled lease
            var detail = store.findLeaseDetail(cid, 12_345L).orElseThrow();
            long slicesSum = detail.slices().stream().mapToLong(s -> s.durationNanos()).sum();
            assertEquals(detail.durationNanos(), slicesSum);
        }
    }
}
