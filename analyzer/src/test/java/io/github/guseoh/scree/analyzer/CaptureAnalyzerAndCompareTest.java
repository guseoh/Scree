package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;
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
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CaptureAnalyzerAndCompareTest {
    private static final long MS = 1_000_000L;

    @Test
    void detectsNPlusOneOsivPeakActiveLockMappingAndComparesBeforeAfter() {
        AnalyzedCapture before = CaptureAnalyzer.analyze(buildEvents("cap-before", "before", 6, true, true), 5);
        AnalyzedCapture after = CaptureAnalyzer.analyze(buildEvents("cap-after", "after", 1, false, false), 5);

        assertEquals("COMPLETE", before.overview().completeness());
        assertEquals(1, before.overview().peakActiveLeases());
        assertEquals(1, before.overview().nPlusOneSuspectedLeases());
        assertEquals(1, before.overview().nPlusOneSuspectedRequests());
        assertEquals(0, before.overview().osivExtendedLeases(), "holding without SQL is not OSIV");
        assertEquals(1, before.overview().postTxIdleHoldLeases());
        assertEquals(1, before.overview().lockWaitObservations());
        assertEquals(1L, before.lockWaitEdges().getFirst().waiterLeaseId());
        assertEquals("MATCHED", before.lockWaitEdges().getFirst().waiterMappingStatus());
        assertEquals("UNMATCHED", before.lockWaitEdges().getFirst().blockerMappingStatus());
        assertEquals(6, before.sqlHotspots().getFirst().maxPerLeaseRepeat());

        assertEquals(0, after.overview().nPlusOneSuspectedLeases());
        assertEquals(0, after.overview().osivExtendedLeases());
        assertEquals(0, after.overview().lockWaitObservations());

        CompareReport diff = CompareEngine.compare(before, after);
        assertTrue(diff.kpiDiff().p95LeaseDurationMs().delta() < 0);
        assertEquals(-1, diff.kpiDiff().nPlusOneSuspectedLeases().delta());
        assertEquals(-1, diff.kpiDiff().nPlusOneSuspectedRequests().delta());
        assertEquals(-1, diff.kpiDiff().postTxIdleHoldLeases().delta());
        assertEquals(-1, diff.kpiDiff().lockWaitObservations().delta());
        assertEquals(CompareReport.SqlDiffStatus.IMPROVED, diff.sqlDiffs().getFirst().status());

        String perfetto = PerfettoExporter.export(before);
        assertTrue(perfetto.contains("\"traceEvents\""));
        assertTrue(perfetto.contains("Lease#1 GET /api/orders"));
        assertTrue(perfetto.contains("JDBC_EXECUTE"));
    }

    @Test
    void countsRepeatsAcrossTheLeasesOfOneRequest() {
        List<ScreeEvent> events = new ArrayList<>();
        long eid = 0;
        events.add(new CaptureStartEvent(2, "cap-req", ++eid, "CAPTURE_START", 0, 0, 0,
                "request", List.of(), "2026-12-25T00:00:00Z", "25", "0.1.0",
                "hikari", 4, "NORMALIZED", null, 4096, 5000));
        String fullSql = "SELECT * FROM prices WHERE product_id = ? ORDER BY valid_from";
        // Request 1 repeats one query over six leases; request 2 runs six different queries.
        for (long request = 1; request <= 2; request++) {
            for (long i = 0; i < 6; i++) {
                long lease = (request - 1) * 6 + i + 1;
                long at = lease * 20 * MS;
                events.add(new LeaseAcquireEvent(2, "cap-req", ++eid, "LEASE_ACQUIRE", at, at + MS, MS,
                        10, request, null, "hikari", lease, lease, "SUCCESS", "AVAILABLE", 50L, null));
                events.add(new JdbcExecuteEvent(2, "cap-req", ++eid, "JDBC_EXECUTE", at + 2 * MS, at + 4 * MS, 2 * MS,
                        10, request, null, "hikari", lease, "executeQuery", request, null,
                        request == 1 ? "same" : "distinct-" + i,
                        request == 1 && i > 0 ? fullSql.substring(0, 20) : fullSql, "SELECT", "SUCCESS", null));
                events.add(new LeaseReleaseEvent(2, "cap-req", ++eid, "LEASE_RELEASE", at + 5 * MS, at + 6 * MS, MS,
                        10, request, null, "hikari", lease, "close", request, null, "SUCCESS", null));
            }
            events.add(new HttpRequestEvent(2, "cap-req", ++eid, "HTTP_REQUEST", 0, 300 * MS, 300 * MS,
                    10, request, null, "GET", request == 1 ? "/repeat" : "/distinct", 200, "SUCCESS", null));
        }
        events.add(new CaptureEndEvent(2, "cap-req", ++eid, "CAPTURE_END", 300 * MS, 301 * MS, MS,
                "COMPLETE", eid - 1, eid - 1, 0, 0, 0, 0, false, false));

        AnalyzedCapture analyzed = CaptureAnalyzer.analyze(events, 5);
        assertEquals(0, analyzed.overview().nPlusOneSuspectedLeases());
        assertEquals(1, analyzed.overview().nPlusOneSuspectedRequests());
        assertTrue(analyzed.overview().topRoutes().stream().allMatch(
                r -> r.avgSqlPerRequest() == 6.0 && r.avgSqlPerLease() == 1.0));

        var repeated = analyzed.sqlHotspots().stream()
                .filter(h -> h.sqlFingerprint().equals("same")).findFirst().orElseThrow();
        assertEquals(1, repeated.maxPerLeaseRepeat());
        assertEquals(6, repeated.maxPerRequestRepeat());
        assertEquals(1, repeated.nPlusOneSuspectedRequests());
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L), repeated.sampleLeaseIds());
        assertEquals(fullSql, repeated.sqlTemplate(), "shortened repeats must not replace the full text");
    }

    @Test
    void attributesExternalIoExclusivelyAndPreservesCallSite() {
        List<ScreeEvent> events = new ArrayList<>();
        long eid = 0;
        events.add(new CaptureStartEvent(2, "cap-ext", ++eid, "CAPTURE_START", 0, 0, 0,
                "ext-io", List.of(), "2026-12-25T00:00:00Z", "25", "0.1.0",
                "hikari", 4, "NORMALIZED", null, 4096, 5000));
        events.add(new LeaseAcquireEvent(2, "cap-ext", ++eid, "LEASE_ACQUIRE", 0, 10 * MS, 10 * MS,
                10, 1L, 100L, "hikari", 1L, 1L, "SUCCESS", "AVAILABLE", 50L, null));
        events.add(new JdbcExecuteEvent(2, "cap-ext", ++eid, "JDBC_EXECUTE", 12 * MS, 22 * MS, 10 * MS,
                10, 1L, 100L, "hikari", 1L, "executeQuery", 1L, 100L,
                "fp1", "SELECT 1", "SELECT", "SUCCESS", null));
        events.add(new ExternalIoEvent(2, "cap-ext", ++eid, "EXTERNAL_IO", 25 * MS, 125 * MS, 100 * MS,
                10, 1L, 100L, "HTTP", "POST", "pg.example", "/v1/pay", 200, "SUCCESS", null));
        events.add(new LeaseReleaseEvent(2, "cap-ext", ++eid, "LEASE_RELEASE", 130 * MS, 132 * MS, 2 * MS,
                10, 1L, null, "hikari", 1L, "close", 1L, 100L, "SUCCESS", null,
                "com.example.PayService.charge(PayService.java:44)"));
        events.add(new CaptureEndEvent(2, "cap-ext", ++eid, "CAPTURE_END", 135 * MS, 136 * MS, MS,
                "COMPLETE", eid - 1, eid - 1, 0, 0, 0, 0, false, false));

        AnalyzedCapture analyzed = CaptureAnalyzer.analyze(events);
        assertEquals(1, analyzed.leases().size());
        var lease = analyzed.leases().getFirst();
        assertEquals("com.example.PayService.charge(PayService.java:44)", lease.callSite());

        long extIoNanos = analyzed.timeSlices().stream()
                .filter(s -> s.attribution() == AttributionCategory.EXTERNAL_IO_OBSERVED)
                .mapToLong(AnalyzedCapture.LeaseTimeSliceRecord::durationNanos)
                .sum();
        assertEquals(100 * MS, extIoNanos);

        long totalSliceNanos = analyzed.timeSlices().stream()
                .mapToLong(AnalyzedCapture.LeaseTimeSliceRecord::durationNanos)
                .sum();
        assertEquals(lease.durationNanos(), totalSliceNanos);
        assertTrue(analyzed.jdbcOperations().stream().anyMatch(op -> "EXTERNAL_IO".equals(op.category())));
    }

    private static List<ScreeEvent> buildEvents(String captureId, String label, int nPlusOneCount,
                                                  boolean withOsiv, boolean withLock) {
        List<ScreeEvent> events = new ArrayList<>();
        long eid = 0;
        events.add(new CaptureStartEvent(2, captureId, ++eid, "CAPTURE_START", 0, 0, 0,
                label, List.of("test"), "2026-12-25T00:00:00Z", "25", "0.1.0",
                "hikari", 10, "NORMALIZED", 50, 4096, 5000));
        events.add(new TxBoundaryEvent(2, captureId, ++eid, "TX_BOUNDARY", 1 * MS, 1 * MS, 0,
                10, 1L, 100L, "JPA", "BEFORE_BEGIN", null, null));
        events.add(new LeaseAcquireEvent(2, captureId, ++eid, "LEASE_ACQUIRE", 2 * MS, 12 * MS, 10 * MS,
                10, 1L, 100L, "hikari", 1L, 1L, "SUCCESS", "AVAILABLE", 42L, null));
        events.add(new TxBoundaryEvent(2, captureId, ++eid, "TX_BOUNDARY", 13 * MS, 13 * MS, 0,
                10, 1L, 100L, "JPA", "AFTER_BEGIN", "SUCCESS", null));

        long cursor = 15 * MS;
        for (int i = 0; i < nPlusOneCount; i++) {
            events.add(new JdbcExecuteEvent(2, captureId, ++eid, "JDBC_EXECUTE", cursor, cursor + 10 * MS, 10 * MS,
                    10, 1L, 100L, "hikari", 1L, "executeQuery", 1L, 100L,
                    "aaaa1111bbbb2222", "SELECT * FROM items WHERE order_id = ?", "SELECT", "SUCCESS", null));
            cursor += 12 * MS;
        }
        if (withLock) {
            events.add(new LockPollSampleEvent(2, captureId, ++eid, "LOCK_POLL_SAMPLE", 20 * MS, 22 * MS, 2 * MS,
                    1L, 1, "SUCCESS", null));
            events.add(new LockWaitObservedEvent(2, captureId, ++eid, "LOCK_WAIT_OBSERVED", 20 * MS, 22 * MS, 2 * MS,
                    1L, 42L, 99L, 101L, 102L, "trx1", "trx2", "shop", "items", "PRIMARY", "RECORD", "X", "WAITING"));
        }
        events.add(new JdbcCommitEvent(2, captureId, ++eid, "JDBC_COMMIT", cursor, cursor + 5 * MS, 5 * MS,
                10, 1L, 100L, "hikari", 1L, "commit", 1L, 100L, "SUCCESS", null));
        cursor += 5 * MS;
        events.add(new TxBoundaryEvent(2, captureId, ++eid, "TX_BOUNDARY", cursor, cursor, 0,
                10, 1L, 100L, "JPA", "AFTER_COMMIT", "SUCCESS", null));

        if (withOsiv) {
            cursor += 50 * MS; // connection held after commit!
        }
        events.add(new LeaseReleaseEvent(2, captureId, ++eid, "LEASE_RELEASE", cursor, cursor + 2 * MS, 2 * MS,
                10, 1L, null, "hikari", 1L, "close", 1L, 100L, "SUCCESS", null));
        long reqEnd = cursor + 4 * MS;
        events.add(new HttpRequestEvent(2, captureId, ++eid, "HTTP_REQUEST", 0, reqEnd, reqEnd,
                10, 1L, null, "GET", "/api/orders", 200, "SUCCESS", null));
        events.add(new CaptureEndEvent(2, captureId, ++eid, "CAPTURE_END", reqEnd, reqEnd + MS, MS,
                "COMPLETE", eid - 1, eid - 1, 0, 0, 0, 0, false, false));
        return events;
    }
}
