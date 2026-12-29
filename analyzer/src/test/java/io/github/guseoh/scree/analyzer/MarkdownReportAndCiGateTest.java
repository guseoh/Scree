package io.github.guseoh.scree.analyzer;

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
import io.github.guseoh.scree.core.event.ScreeEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MarkdownReportAndCiGateTest {
    private static final long MS = 1_000_000L;

    @Test
    void exportsMarkdownAndTextReportsAndEvaluatesCiGateThresholds() {
        AnalyzedCapture slow = CaptureAnalyzer.analyze(buildSample("cap-slow", "Before", 6, 80), 5);
        AnalyzedCapture fast = CaptureAnalyzer.analyze(buildSample("cap-fast", "After", 1, 5), 5);

        String md = MarkdownReportExporter.exportCapture(slow);
        assertTrue(md.contains("# Scree Connection Pool Analysis — Before"));
        assertTrue(md.contains("## Key Metrics"));
        assertTrue(md.contains("## Exclusive Lease Time Attribution"));
        assertTrue(md.contains("## Top SQL Hotspots"));

        CompareReport cmp = CompareEngine.compare(slow, fast);
        String cmpMd = MarkdownReportExporter.exportCompare(cmp);
        assertTrue(cmpMd.contains("# Scree Before-After Comparison"));
        assertTrue(cmpMd.contains("P95 Acquire Wait"));
        assertTrue(cmpMd.contains("IMPROVED"));

        String text = MarkdownReportExporter.exportTextSummary(fast);
        assertTrue(text.contains("Scree Analysis: After"));

        var strict = new CiGateEvaluator.Thresholds(20.0, 50.0, 0L, 0L, 0L, null, true);
        var failed = CiGateEvaluator.evaluate(slow, strict);
        assertFalse(failed.passed());
        assertTrue(failed.violations().stream().anyMatch(v -> "p95AcquireWaitMs".equals(v.metric())));
        assertTrue(failed.violations().stream().anyMatch(v -> "nPlusOneSuspectedLeases".equals(v.metric())));

        var perRequest = CiGateEvaluator.evaluate(slow.overview(),
                new CiGateEvaluator.Thresholds(null, null, null, null, null, null, false, 0L, 0L, null, null, null));
        assertEquals(List.of("nPlusOneSuspectedRequests"),
                perRequest.violations().stream().map(CiGateEvaluator.Violation::metric).toList());

        List<ScreeEvent> nested = new ArrayList<>(buildSample("cap-nested", "Nested", 1, 5));
        nested.add(new LeaseAcquireEvent(2, "cap-nested", 100, "LEASE_ACQUIRE", 6 * MS, 6 * MS, 0,
                10, 1L, 101L, "hikari", 2L, 2L, "SUCCESS", "AVAILABLE", 12L, null));
        nested.add(new ExternalIoEvent(2, "cap-nested", 101, "EXTERNAL_IO", 6 * MS, 8 * MS, 2 * MS,
                10, 1L, 101L, "HTTP", "GET", "stock.example", "/items/1", 200, "SUCCESS", null));
        AnalyzedCapture risky = CaptureAnalyzer.analyze(nested);
        var usage = CiGateEvaluator.evaluate(risky.overview(), new CiGateEvaluator.Thresholds(
                null, null, null, null, null, null, false, null, null, 0L, 0L, 0L));
        assertEquals(List.of("concurrentLeaseRequests", "externalIoInTxCalls"),
                usage.violations().stream().map(CiGateEvaluator.Violation::metric).toList());
        String riskyMd = MarkdownReportExporter.exportCapture(risky);
        assertTrue(riskyMd.contains("| `CONCURRENT_LEASES` | `GET /api/items` | 1 | 2 | — | #2 |"), riskyMd);
        assertTrue(riskyMd.contains("| `EXTERNAL_IO_IN_TX` | `GET /api/items` | 1 | 1 | `stock.example` x1, 2.00 ms |"), riskyMd);

        var passed = CiGateEvaluator.evaluate(fast, strict);
        assertTrue(passed.passed(), () -> "Expected pass, got violations: " + passed.violations());
    }

    @Test
    void strictGateRequiresSuccessfulPollingOnlyWhenCheckingLocks() {
        var strict = new CiGateEvaluator.Thresholds(null, null, null, null, null, 0L, true);
        var events = buildSample("c", "polls", 1, 1);
        assertFalse(CiGateEvaluator.evaluate(CaptureAnalyzer.analyze(events), strict).passed());
        events.add(new LockPollSampleEvent(2, "c", 100, "LOCK_POLL_SAMPLE", 0, MS, MS, 1, 0, "FAILURE", null));
        var failed = CiGateEvaluator.evaluate(CaptureAnalyzer.analyze(events), strict);
        assertEquals("lockPollSamples", failed.violations().getFirst().metric());
        events.add(new LockPollSampleEvent(2, "c", 101, "LOCK_POLL_SAMPLE", MS, 2 * MS, MS, 2, 0, "SUCCESS", null));
        assertTrue(CiGateEvaluator.evaluate(CaptureAnalyzer.analyze(events), strict).passed());
    }

    @Test
    void strictGateRejectsMissingOrPartialFingerprintsAndEmptyTimings() {
        var strict = new CiGateEvaluator.Thresholds(null, null, null, 0L, null, null, true);
        var events = buildSample("c", "sql", 1, 1);
        var start = events.set(0, new CaptureStartEvent(2, "c", 1, "CAPTURE_START", 0, 0, 0,
                "sql", List.of(), "", "25", "test", "pool", 4, "OFF", null, 1024, 2000));
        var disabled = CaptureAnalyzer.analyze(events);
        assertFalse(CiGateEvaluator.evaluate(disabled, strict).passed());
        assertTrue(CiGateEvaluator.evaluate(disabled,
                new CiGateEvaluator.Thresholds(null, null, null, 0L, null, null, false)).passed());
        events.set(0, start);
        events.set(events.size() - 1, new CaptureEndEvent(2, "c", 100, "CAPTURE_END", 20 * MS, 21 * MS, MS,
                "COMPLETE", 6, 6, 0, 0, 0, 0, false, false, 0, 1));
        assertFalse(CiGateEvaluator.evaluate(CaptureAnalyzer.analyze(events), strict).passed());
        var empty = CaptureAnalyzer.analyze(List.of(start, buildSample("c", "empty", 0, 1).getLast()));
        var times = new CiGateEvaluator.Thresholds(10.0, 10.0, null, null, null, null, true);
        assertEquals(2, CiGateEvaluator.evaluate(empty, times).violations().size());
    }

    @Test
    void distinguishesFixedAndGrowingQueriesFromWrites() {
        var growing = new java.util.TreeMap<Integer, AnalyzedCapture>();
        var fixed = new java.util.TreeMap<Integer, AnalyzedCapture>();
        for (int size : List.of(1, 5, 20)) {
            growing.put(size, CaptureAnalyzer.analyze(buildSample("g", "g", size, 1)));
            fixed.put(size, CaptureAnalyzer.analyze(buildSample("f", "f", 6, 1)));
        }
        assertEquals("GROWING_SELECT_CANDIDATE", QueryPatterns.compare(growing).getFirst().classification());
        assertEquals("FIXED_REPEAT", QueryPatterns.compare(fixed).getFirst().classification());
        var events = buildSample("w", "w", 6, 1);
        events.replaceAll(e -> e instanceof JdbcExecuteEvent x
                ? new JdbcExecuteEvent(2, "w", x.eventId(), x.type(), x.startOffsetNanos(), x.endOffsetNanos(),
                        x.durationNanos(), 10, 1L, 100L, "hikari", 1L, "executeUpdate", 1L, 100L,
                        "write", null, "UPDATE", "SUCCESS", null) : e);
        var writes = CaptureAnalyzer.analyze(events);
        assertEquals(0, writes.overview().nPlusOneSuspectedRequests());
        assertEquals(0, writes.overview().nPlusOneSuspectedLeases());
        assertEquals(6, writes.sqlHotspots().getFirst().maxPerRequestRepeat());
        assertEquals("REPEATED_WRITE", QueryPatterns.compare(java.util.Map.of(1, writes, 5, writes, 20, writes))
                .getFirst().classification());
    }

    @Test
    void distinguishesHigherLoadFromSlowerExecutions() {
        var events = buildSample("q", "q", 1, 1);
        var base = CaptureAnalyzer.analyze(events);
        var twice = buildSample("q", "q", 2, 1);
        twice.add(new HttpRequestEvent(2, "q", 200, "HTTP_REQUEST", 0, MS, MS,
                11, 2L, null, "GET", "/api/items", 200, "SUCCESS", null));
        var diff = CompareEngine.compare(base, CaptureAnalyzer.analyze(twice)).sqlDiffs().getFirst();
        assertEquals(CompareReport.SqlDiffStatus.UNCHANGED, diff.status());
        assertEquals(1.0, diff.targetCallsPerRequest());
        events.replaceAll(e -> e instanceof JdbcExecuteEvent x
                ? new JdbcExecuteEvent(2, "q", x.eventId(), x.type(), x.startOffsetNanos(), x.endOffsetNanos() + MS,
                        x.durationNanos() + MS, 10, 1L, 100L, "hikari", 1L, "executeQuery", 1L, 100L,
                        "fp1", null, "SELECT", "SUCCESS", null) : e);
        assertEquals(CompareReport.SqlDiffStatus.REGRESSED, CompareEngine.compare(
                CaptureAnalyzer.analyze(twice), CaptureAnalyzer.analyze(events)).sqlDiffs().getFirst().status());
    }

    private static List<ScreeEvent> buildSample(String cid, String label, int repeats, long waitMs) {
        List<ScreeEvent> events = new ArrayList<>();
        long eid = 0;
        events.add(new CaptureStartEvent(2, cid, ++eid, "CAPTURE_START", 0, 0, 0,
                label, List.of(), "2026-12-25T00:00:00Z", "25", "0.1.0",
                "hikari", 4, "NORMALIZED", null, 1024, 2000));
        events.add(new LeaseAcquireEvent(2, cid, ++eid, "LEASE_ACQUIRE", 0, waitMs * MS, waitMs * MS,
                10, 1L, 100L, "hikari", 1L, 1L, "SUCCESS", "AVAILABLE", 11L, null));
        long c = waitMs * MS + 2 * MS;
        for (int i = 0; i < repeats; i++) {
            events.add(new JdbcExecuteEvent(2, cid, ++eid, "JDBC_EXECUTE", c, c + 4 * MS, 4 * MS,
                    10, 1L, 100L, "hikari", 1L, "executeQuery", 1L, 100L,
                    "fp1", "SELECT * FROM items WHERE id = ?", "SELECT", "SUCCESS", null));
            c += 5 * MS;
        }
        events.add(new JdbcCommitEvent(2, cid, ++eid, "JDBC_COMMIT", c, c + 2 * MS, 2 * MS,
                10, 1L, 100L, "hikari", 1L, "commit", 1L, 100L, "SUCCESS", null));
        c += 3 * MS;
        events.add(new LeaseReleaseEvent(2, cid, ++eid, "LEASE_RELEASE", c, c + MS, MS,
                10, 1L, null, "hikari", 1L, "close", 1L, 100L, "SUCCESS", null));
        events.add(new HttpRequestEvent(2, cid, ++eid, "HTTP_REQUEST", 0, c + 2 * MS, c + 2 * MS,
                10, 1L, null, "GET", "/api/items", 200, "SUCCESS", null));
        events.add(new CaptureEndEvent(2, cid, ++eid, "CAPTURE_END", c + 2 * MS, c + 3 * MS, MS,
                "COMPLETE", eid - 1, eid - 1, 0, 0, 0, 0, false, false));
        return events;
    }
}
