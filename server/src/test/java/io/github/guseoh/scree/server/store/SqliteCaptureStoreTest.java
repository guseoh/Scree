package io.github.guseoh.scree.server.store;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.CompareReport;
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
import io.github.guseoh.scree.core.event.TxBoundaryEvent;
import io.github.guseoh.scree.server.store.StoreModels.CaptureSummaryView;
import io.github.guseoh.scree.server.store.StoreModels.LeaseDetailView;
import io.github.guseoh.scree.server.store.StoreModels.SqlHotspotView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SqliteCaptureStoreTest {
    private static final long MS = 1_000_000L;
    @TempDir Path temp;

    @Test
    void initializesWalPersistsAnalyzedCaptureSupportsQueriesCompareAndCascadeDelete() {
        Path dbPath = temp.resolve("scree.db");
        try (SqliteCaptureStore store = new SqliteCaptureStore(dbPath, 4)) {
            store.initialize();
            assertEquals("wal", store.journalMode().toLowerCase());

            List<ScreeEvent> beforeEvents = sampleEvents("cap-1", "before", 5, 42L);
            List<ScreeEvent> afterEvents = sampleEvents("cap-2", "after", 1, 42L);

            store.upsertCaptureStart((CaptureStartEvent) beforeEvents.getFirst(), temp.resolve("before.jsonl"));
            store.finalizeCapture("cap-1", CaptureAnalyzer.analyze(beforeEvents, 5), 1000L, beforeEvents.size());
            // Idempotent re-finalize must not duplicate rows
            store.finalizeCapture("cap-1", CaptureAnalyzer.analyze(beforeEvents, 5), 1000L, beforeEvents.size());

            store.upsertCaptureStart((CaptureStartEvent) afterEvents.getFirst(), temp.resolve("after.jsonl"));
            store.finalizeCapture("cap-2", CaptureAnalyzer.analyze(afterEvents, 5), 500L, afterEvents.size());

            List<CaptureSummaryView> all = store.listCaptures(null, null);
            assertEquals(2, all.size());
            assertEquals(1, store.listCaptures("bef", null).size());
            assertTrue(store.updateCaptureMetadata("cap-1", "before-updated", List.of("checkout", "k6")));
            assertEquals("before-updated", store.findCapture("cap-1").orElseThrow().label());
            assertEquals(1, store.listCaptures(null, "checkout").size());

            var overview = store.findOverview("cap-1").orElseThrow();
            assertEquals(1, overview.totalLeases());
            assertEquals(1, overview.nPlusOneSuspectedLeases());
            assertEquals(1, overview.observedPhysicalSessions());

            TimelineView window = store.findTimeline("cap-1", 0L, 1_000 * MS, "GET /api/orders", false, 100).orElseThrow();
            assertEquals(1, window.lanes().size());
            assertEquals(42L, window.lanes().getFirst().mysqlConnectionId());
            assertEquals(1, window.lanes().getFirst().leases().size());
            assertFalse(window.lanes().getFirst().leases().getFirst().slices().isEmpty());

            LeaseDetailView detail = store.findLeaseDetail("cap-1", 1L).orElseThrow();
            assertEquals(5, detail.operations().stream().filter(o -> "JDBC_EXECUTE".equals(o.category())).count());
            assertEquals(detail.durationNanos(),
                    detail.slices().stream().mapToLong(s -> s.durationNanos()).sum());

            List<SqlHotspotView> hotspots = store.findSqlHotspots("cap-1", "nPlusOne", 5);
            assertEquals(1, hotspots.size());
            assertEquals(1, hotspots.getFirst().nPlusOneSuspectedLeases());

            var locks = store.findLocks("cap-1").orElseThrow();
            assertTrue(locks.polling().enabled());
            assertEquals(50, locks.polling().configuredIntervalMs());
            assertEquals(1, locks.polling().sampleCount());
            assertEquals(1, locks.edges().size());
            assertEquals("MATCHED", locks.edges().getFirst().waiterMappingStatus());
            assertEquals("UNMATCHED", locks.edges().getFirst().blockerMappingStatus());
            assertEquals("EXTERNAL_SESSION", locks.nodes().stream()
                    .filter(n -> n.mysqlConnectionId() == 999L).findFirst().orElseThrow().kind());
            assertEquals(1, detail.lockWaitEdges().size());

            CompareReport report = store.compare("cap-1", "cap-2");
            assertEquals("before-updated", report.base().label());
            assertEquals("after", report.target().label());
            assertTrue(report.kpiDiff().p95LeaseDurationMs().delta() < 0);
            assertEquals(-1, report.kpiDiff().nPlusOneSuspectedLeases().delta());

            assertTrue(store.deleteCapture("cap-1"));
            assertTrue(store.findCapture("cap-1").isEmpty());
            assertTrue(store.findLeaseDetail("cap-1", 1L).isEmpty());
            assertTrue(store.findSqlHotspots("cap-1", "totalTime", 5).isEmpty());
        }
    }

    @Test
    void supportsConcurrentWriterAndMultipleReadersWithoutBusyErrors() throws Exception {
        Path dbPath = temp.resolve("concurrent.db");
        try (SqliteCaptureStore store = new SqliteCaptureStore(dbPath, 4)) {
            store.initialize();
            CaptureStartEvent start = new CaptureStartEvent(2, "live", 1, "CAPTURE_START", 0, 0, 0,
                    "live-test", List.of(), "2026-12-25T00:00:00Z", "25", "0.1.0",
                    "hikari", 10, "NORMALIZED", 50, 4096, 5000);
            store.upsertCaptureStart(start, temp.resolve("live.jsonl"));

            int writerBatches = 20;
            int readerThreads = 4;
            CountDownLatch go = new CountDownLatch(1);
            AtomicInteger readsCompleted = new AtomicInteger();

            try (ExecutorService pool = Executors.newFixedThreadPool(readerThreads + 1)) {
                Future<?> writerFuture = pool.submit(() -> {
                    go.await();
                    long eventId = 1;
                    for (int b = 0; b < writerBatches; b++) {
                        List<ScreeEvent> batch = new ArrayList<>();
                        for (int i = 0; i < 10; i++) {
                            long eid = ++eventId;
                            batch.add(new JdbcExecuteEvent(2, "live", eid, "JDBC_EXECUTE",
                                    eid * MS, (eid + 2) * MS, 2 * MS, 1, 1L, 1L,
                                    "hikari", 1L, "executeQuery", 1L, 1L,
                                    "fp1", "SELECT 1", "SELECT", "SUCCESS", null));
                        }
                        store.saveIngestBatch("live", batch, (b + 1) * 500L, eventId);
                    }
                    return null;
                });

                List<Future<?>> readers = new ArrayList<>();
                for (int r = 0; r < readerThreads; r++) {
                    readers.add(pool.submit(() -> {
                        go.await();
                        for (int i = 0; i < 40; i++) {
                            assertTrue(store.findCapture("live").isPresent());
                            assertTrue(store.findCheckpoint("live").isPresent() || i < 5);
                            readsCompleted.incrementAndGet();
                        }
                        return null;
                    }));
                }

                go.countDown();
                writerFuture.get(15, TimeUnit.SECONDS);
                for (Future<?> f : readers) {
                    f.get(15, TimeUnit.SECONDS);
                }
            }

            assertEquals(readerThreads * 40, readsCompleted.get());
            assertEquals(writerBatches * 500L, store.findCheckpoint("live").orElseThrow().byteOffset());
        }
    }

    private static List<ScreeEvent> sampleEvents(String captureId, String label, int sqlRepeats, long connId) {
        List<ScreeEvent> events = new ArrayList<>();
        long eid = 0;
        events.add(new CaptureStartEvent(2, captureId, ++eid, "CAPTURE_START", 0, 0, 0,
                label, List.of(), "2026-12-25T00:00:00Z", "25", "0.1.0",
                "hikari", 10, "NORMALIZED", 50, 4096, 5000));
        events.add(new TxBoundaryEvent(2, captureId, ++eid, "TX_BOUNDARY", 1 * MS, 1 * MS, 0,
                1, 1L, 10L, "JDBC", "BEFORE_BEGIN", null, null));
        events.add(new LeaseAcquireEvent(2, captureId, ++eid, "LEASE_ACQUIRE", 2 * MS, 5 * MS, 3 * MS,
                1, 1L, 10L, "hikari", 1L, 1L, "SUCCESS", "AVAILABLE", connId, null));
        long cursor = 6 * MS;
        for (int i = 0; i < sqlRepeats; i++) {
            events.add(new JdbcExecuteEvent(2, captureId, ++eid, "JDBC_EXECUTE", cursor, cursor + 10 * MS, 10 * MS,
                    1, 1L, 10L, "hikari", 1L, "executeQuery", 1L, 10L,
                    "deadbeef01234567", "SELECT * FROM orders WHERE id = ?", "SELECT", "SUCCESS", null));
            cursor += 12 * MS;
        }
        if ("cap-1".equals(captureId)) {
            events.add(new LockPollSampleEvent(2, captureId, ++eid, "LOCK_POLL_SAMPLE", 10 * MS, 12 * MS, 2 * MS,
                    1L, 1, "SUCCESS", null));
            events.add(new LockWaitObservedEvent(2, captureId, ++eid, "LOCK_WAIT_OBSERVED", 10 * MS, 12 * MS, 2 * MS,
                    1L, connId, 999L, 101L, 199L, "trxW", "trxB", "shop", "orders", "PRIMARY", "RECORD", "X", "WAITING"));
        }
        events.add(new JdbcCommitEvent(2, captureId, ++eid, "JDBC_COMMIT", cursor, cursor + 3 * MS, 3 * MS,
                1, 1L, 10L, "hikari", 1L, "commit", 1L, 10L, "SUCCESS", null));
        cursor += 4 * MS;
        events.add(new LeaseReleaseEvent(2, captureId, ++eid, "LEASE_RELEASE", cursor, cursor + 2 * MS, 2 * MS,
                1, 1L, null, "hikari", 1L, "close", 1L, 10L, "SUCCESS", null));
        events.add(new HttpRequestEvent(2, captureId, ++eid, "HTTP_REQUEST", 0, cursor + 3 * MS, cursor + 3 * MS,
                1, 1L, null, "GET", "/api/orders", 200, "SUCCESS", null));
        events.add(new CaptureEndEvent(2, captureId, ++eid, "CAPTURE_END", cursor + 3 * MS, cursor + 4 * MS, MS,
                "COMPLETE", eid - 1, eid - 1, 0, 0, 0, 0, false, false));
        return events;
    }
}
