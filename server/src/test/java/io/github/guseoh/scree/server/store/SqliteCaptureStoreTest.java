package io.github.guseoh.scree.server.store;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.CompareReport;
import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.ExternalIoEvent;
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
                            store.findCheckpoint("live");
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

    @Test
    void reportsRequestLevelRepeatsIdleHoldsAndFullSqlFromTheStore() throws Exception {
        List<ScreeEvent> events = new ArrayList<>();
        long eid = 0;
        String fullSql = "SELECT " + "p.column_name, ".repeat(80) + "p.id FROM products p ORDER BY p.price";
        events.add(new CaptureStartEvent(2, "cap-req", ++eid, "CAPTURE_START", 0, 0, 0,
                "request", List.of(), "2026-12-25T00:00:00Z", "25", "0.1.0",
                "hikari", 10, "NORMALIZED", 50, 4096, 5000));
        for (long lease = 1; lease <= 6; lease++) {
            long at = lease * 100 * MS;
            events.add(new TxBoundaryEvent(2, "cap-req", ++eid, "TX_BOUNDARY", at, at, 0,
                    1, 1L, lease, "JDBC", "BEFORE_BEGIN", null, null));
            events.add(new LeaseAcquireEvent(2, "cap-req", ++eid, "LEASE_ACQUIRE", at, at + MS, MS,
                    1, 1L, lease, "hikari", lease, lease, "SUCCESS", "AVAILABLE", 42L, null));
            events.add(new JdbcExecuteEvent(2, "cap-req", ++eid, "JDBC_EXECUTE", at + 2 * MS, at + 4 * MS, 2 * MS,
                    1, 1L, lease, "hikari", lease, "executeQuery", 1L, lease,
                    "feedfacecafebeef", lease == 1 ? fullSql : fullSql.substring(0, 512), "SELECT", "SUCCESS", null));
            events.add(new JdbcCommitEvent(2, "cap-req", ++eid, "JDBC_COMMIT", at + 5 * MS, at + 6 * MS, MS,
                    1, 1L, lease, "hikari", lease, "commit", 1L, lease, "SUCCESS", null));
            events.add(new TxBoundaryEvent(2, "cap-req", ++eid, "TX_BOUNDARY", at + 6 * MS, at + 6 * MS, 0,
                    1, 1L, lease, "JDBC", "AFTER_COMMIT", "SUCCESS", null));
            long release = at + (lease == 6 ? 40 : 6) * MS;
            events.add(new LeaseReleaseEvent(2, "cap-req", ++eid, "LEASE_RELEASE", release, release + MS, MS,
                    1, 1L, null, "hikari", lease, "close", 1L, lease, "SUCCESS", null));
        }
        events.add(new HttpRequestEvent(2, "cap-req", ++eid, "HTTP_REQUEST", 0, 700 * MS, 700 * MS,
                1, 1L, null, "GET", "/api/recommendations", 200, "SUCCESS", null));
        events.add(new CaptureEndEvent(2, "cap-req", ++eid, "CAPTURE_END", 700 * MS, 701 * MS, MS,
                "COMPLETE", eid - 1, eid - 1, 0, 0, 0, 0, false, false));

        AnalyzedCapture analyzed = CaptureAnalyzer.analyze(events, 5);
        try (SqliteCaptureStore store = new SqliteCaptureStore(temp.resolve("request.db"))) {
            store.initialize();
            store.upsertCaptureStart((CaptureStartEvent) events.getFirst(), temp.resolve("request.jsonl"));
            store.finalizeCapture("cap-req", analyzed, 1000L, events.size());

            var overview = store.findOverview("cap-req").orElseThrow();
            assertEquals(analyzed.overview().nPlusOneSuspectedRequests(), overview.nPlusOneSuspectedRequests());
            assertEquals(1, overview.nPlusOneSuspectedRequests());
            assertEquals(0, overview.nPlusOneSuspectedLeases());
            assertEquals(0, overview.osivExtendedLeases());
            assertEquals(1, overview.postTxIdleHoldLeases());
            assertEquals(6.0, overview.topRoutes().getFirst().avgSqlPerRequest());
            assertEquals(1.0, overview.topRoutes().getFirst().avgSqlPerLease());

            var hotspot = store.findSqlHotspots("cap-req", "nPlusOne", 5).getFirst();
            assertEquals(6, hotspot.maxPerRequestRepeat());
            assertEquals(1, hotspot.nPlusOneSuspectedRequests());
            assertEquals(fullSql, hotspot.sqlTemplate());

            var idleLease = store.findLeaseDetail("cap-req", 6L).orElseThrow();
            assertTrue(idleLease.postTxIdleHold());
            assertFalse(idleLease.osivExtended());
            assertTrue(idleLease.operations().stream().anyMatch(op -> fullSql.equals(op.sqlTemplate())),
                    "a repeated execution shows the full statement");
        }
    }

    @Test
    void storesOneExternalCallForEveryLeaseHeldDuringItAndReportsRiskyPoolUsage() {
        try (SqliteCaptureStore store = new SqliteCaptureStore(temp.resolve("usage.db"))) {
            store.initialize();
            List<ScreeEvent> events = new ArrayList<>();
            long eid = 0;
            events.add(new CaptureStartEvent(2, "cap-usage", ++eid, "CAPTURE_START", 0, 0, 0,
                    "usage", List.of(), "2026-12-25T00:00:00Z", "25", "0.1.0", "hikari", 4, "NORMALIZED", null, 4096, 5000));
            // The outer transaction keeps lease 1 while a nested one borrows lease 2 and calls a remote service.
            events.add(new LeaseAcquireEvent(2, "cap-usage", ++eid, "LEASE_ACQUIRE", 0, MS, MS,
                    1, 1L, 10L, "hikari", 1L, 1L, "SUCCESS", "AVAILABLE", 50L, null));
            events.add(new LeaseAcquireEvent(2, "cap-usage", ++eid, "LEASE_ACQUIRE", 2 * MS, 3 * MS, MS,
                    1, 1L, 11L, "hikari", 2L, 2L, "SUCCESS", "AVAILABLE", 51L, null));
            events.add(new ExternalIoEvent(2, "cap-usage", ++eid, "EXTERNAL_IO", 4 * MS, 34 * MS, 30 * MS,
                    1, 1L, 11L, "HTTP", "POST", "pay.example", "/v1/charge", 200, "SUCCESS", null));
            for (long lease = 2; lease >= 1; lease--) {
                long at = (40 - lease) * MS;
                events.add(new LeaseReleaseEvent(2, "cap-usage", ++eid, "LEASE_RELEASE", at, at + MS / 2, MS / 2,
                        1, 1L, null, "hikari", lease, "close", 1L, 9L + lease, "SUCCESS", null));
            }
            events.add(new HttpRequestEvent(2, "cap-usage", ++eid, "HTTP_REQUEST", 0, 45 * MS, 45 * MS,
                    1, 1L, null, "POST", "/api/pay", 200, "SUCCESS", null));
            events.add(new CaptureEndEvent(2, "cap-usage", ++eid, "CAPTURE_END", 46 * MS, 47 * MS, MS,
                    "INCOMPLETE", eid - 1, eid - 1, 0, 0, 0, 0, false, false, 3, 2));

            AnalyzedCapture analyzed = CaptureAnalyzer.analyze(events);
            store.upsertCaptureStart((CaptureStartEvent) events.getFirst(), temp.resolve("usage.jsonl"));
            store.finalizeCapture("cap-usage", analyzed, 1000L, events.size());

            var overview = store.findOverview("cap-usage").orElseThrow();
            assertEquals(1, overview.concurrentLeaseRequests());
            assertEquals(1, overview.externalIoInTxCalls(), "one call held by two leases is still one call");
            assertEquals(0, overview.repeatedAcquireRequests());
            assertEquals(analyzed.overview().connectionWarnings(), overview.connectionWarnings());
            assertEquals("POST /api/pay", overview.connectionWarnings().getFirst().route());
            assertTrue(overview.warnings().containsAll(List.of("OBSERVATION_FAILED:3", "SQL_ANALYSIS_FAILED:2")));
            for (long lease = 1; lease <= 2; lease++) {
                assertTrue(store.findLeaseDetail("cap-usage", lease).orElseThrow().operations().stream()
                        .anyMatch(op -> "EXTERNAL_IO".equals(op.category())), "lease " + lease + " shows the call");
            }
        }
    }

    @Test
    void upgradesADatabaseWithTheOldOperationKeyWithoutLosingRows() throws Exception {
        Path db = temp.resolve("old.db");
        try (SqliteCaptureStore store = new SqliteCaptureStore(db)) {
            store.initialize();
            List<ScreeEvent> events = sampleEvents("cap-old", "old", 3, 50L);
            store.upsertCaptureStart((CaptureStartEvent) events.getFirst(), temp.resolve("old.jsonl"));
            store.finalizeCapture("cap-old", CaptureAnalyzer.analyze(events), 1000L, events.size());
        }
        int rows;
        try (var conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + db); var stmt = conn.createStatement()) {
            String ddl;
            try (var rs = stmt.executeQuery("SELECT sql FROM sqlite_master WHERE name = 'jdbc_operations'")) {
                ddl = rs.getString(1);
            }
            stmt.execute("ALTER TABLE jdbc_operations RENAME TO current_ops");
            stmt.execute(ddl.replace("(capture_id, event_id, lease_id)", "(capture_id, event_id)"));
            stmt.execute("INSERT INTO jdbc_operations SELECT * FROM current_ops");
            stmt.execute("DROP TABLE current_ops");
            stmt.execute("ALTER TABLE capture_runs DROP COLUMN observation_failures");
            try (var rs = stmt.executeQuery("SELECT COUNT(*) FROM jdbc_operations")) {
                rows = rs.getInt(1);
            }
        }
        assertTrue(rows > 0);
        try (SqliteCaptureStore store = new SqliteCaptureStore(db)) {
            store.initialize();
            assertEquals(rows, store.findLeaseDetail("cap-old", 1L).orElseThrow().operations().size());
            assertTrue(store.findOverview("cap-old").orElseThrow().warnings().isEmpty());
        }
        try (var conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + db); var stmt = conn.createStatement();
             var rs = stmt.executeQuery("SELECT (SELECT SUM(pk > 0) FROM pragma_table_info('jdbc_operations')), "
                     + "(SELECT COUNT(*) FROM pragma_index_list('jdbc_operations') WHERE origin = 'c')")) {
            assertEquals(3, rs.getInt(1), "key columns");
            assertEquals(2, rs.getInt(2), "secondary indexes are rebuilt");
        }
    }

    @Test
    void includesFailedAcquiresInRouteWaitsEvenWithoutALease() {
        List<ScreeEvent> events = sampleEvents("waits", "waits", 1, 42L);
        events.removeIf(e -> e instanceof CaptureEndEvent || e instanceof HttpRequestEvent);
        events.add(new LeaseAcquireEvent(2, "waits", 90, "LEASE_ACQUIRE", 0, 100 * MS, 100 * MS,
                3, 3L, null, "hikari", 4L, null, "FAILURE", null, null, null));
        for (long id = 1; id <= 2; id++) {
            events.add(new LeaseAcquireEvent(2, "waits", 100 + id, "LEASE_ACQUIRE", 30 * MS, 530 * MS, 500 * MS,
                    id, id, null, "hikari", id + 1, null, "FAILURE", null, null, null));
            events.add(new HttpRequestEvent(2, "waits", 200 + id, "HTTP_REQUEST", 0, 540 * MS, 540 * MS,
                    id, id, null, "GET", "/route/" + id, 503, "FAILURE", null));
        }
        events.add(new CaptureEndEvent(2, "waits", 300, "CAPTURE_END", 540 * MS, 541 * MS, MS,
                "COMPLETE", events.size(), events.size(), 0, 0, 0, 0, false, false));
        var analyzed = CaptureAnalyzer.analyze(events);
        var routes = analyzed.overview().topRoutes();
        assertEquals(2, routes.size());
        routes.forEach(route -> assertEquals(500.0, route.p95AcquireWaitMs()));
        try (var store = new SqliteCaptureStore(temp.resolve("waits.db"))) {
            store.initialize();
            store.upsertCaptureStart((CaptureStartEvent) events.getFirst(), temp.resolve("waits.jsonl"));
            store.finalizeCapture("waits", analyzed, 1000L, events.size());
            var flow = store.requestFlow("waits", 1L);
            assertTrue(flow.stream().anyMatch(row -> "Orders.acquire:12".equals(row.site())));
            assertTrue(flow.stream().anyMatch(row -> "Orders.list:15".equals(row.site())));
            assertTrue(flow.stream().anyMatch(row -> row.leaseId() == null && "FAILURE".equals(row.outcome())));
            assertTrue(store.requestFlow("waits", 999L).isEmpty());
            var pool = store.poolWaits("waits").getFirst();
            assertEquals(1, pool.peak());
            assertEquals(10, pool.capacity());
            assertEquals(3, pool.failures());
            assertEquals(1L, pool.waits().stream().filter(w -> w.attemptId() == 4L)
                    .findFirst().orElseThrow().holders().getFirst().leaseId());
            assertEquals(500.0, pool.p95Ms());
            assertEquals(routes, store.findOverview("waits").orElseThrow().topRoutes());
        }
    }

    @Test
    void repeatedWritesRemainVisibleWithoutNPlusOneWarnings() {
        var events = sampleEvents("write", "write", 6, 42L);
        events.replaceAll(e -> e instanceof JdbcExecuteEvent x
                ? new JdbcExecuteEvent(2, "write", x.eventId(), x.type(), x.startOffsetNanos(), x.endOffsetNanos(),
                        x.durationNanos(), 1, 1L, 10L, "hikari", 1L, "executeUpdate", 1L, 10L,
                        "write", null, "INSERT", "SUCCESS", null) : e);
        try (var store = new SqliteCaptureStore(temp.resolve("writes.db"))) {
            store.initialize();
            store.upsertCaptureStart((CaptureStartEvent) events.getFirst(), temp.resolve("writes.jsonl"));
            store.finalizeCapture("write", CaptureAnalyzer.analyze(events), 1000L, events.size());
            var row = store.findSqlHotspots("write", "totalTime", 5).getFirst();
            assertEquals(6, row.maxPerRequestRepeat());
            assertEquals(0, row.nPlusOneSuspectedRequests());
            assertEquals(0, store.findOverview("write").orElseThrow().nPlusOneSuspectedLeases());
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
                1, 1L, 10L, "hikari", 1L, 1L, "SUCCESS", "AVAILABLE", connId, null, "Orders.acquire:12"));
        long cursor = 6 * MS;
        for (int i = 0; i < sqlRepeats; i++) {
            events.add(new JdbcExecuteEvent(2, captureId, ++eid, "JDBC_EXECUTE", cursor, cursor + 10 * MS, 10 * MS,
                    1, 1L, 10L, "hikari", 1L, "executeQuery", 1L, 10L,
                    "deadbeef01234567", "SELECT * FROM orders WHERE id = ?", "SELECT", "SUCCESS", null, "Orders.list:15"));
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
