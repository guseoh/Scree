package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.LockCorrelationEngine.LockContentionView;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.AttributionBreakdown;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureOverview;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.ConnectionWarning;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.RouteSummary;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.SqlHotspotRecord;
import io.github.guseoh.scree.analyzer.model.CompareReport;
import io.github.guseoh.scree.analyzer.model.CompareReport.AttributionDiff;
import io.github.guseoh.scree.analyzer.model.CompareReport.CountDelta;
import io.github.guseoh.scree.analyzer.model.CompareReport.MetricDelta;
import io.github.guseoh.scree.analyzer.model.CompareReport.RouteDiff;
import io.github.guseoh.scree.analyzer.model.CompareReport.SqlDiff;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Generates GitHub-flavored Markdown and terminal plain-text reports from analyzed captures
 * and Before-After comparisons for PR comments, CI artifacts, and UI downloads.
 */
public final class MarkdownReportExporter {
    private static final double NANOS_PER_MS = 1_000_000.0;
    private static final int MAX_SQL_ROWS = 15;
    private static final int MAX_ROUTE_ROWS = 15;

    private MarkdownReportExporter() {}

    public record SqlSummaryRow(
            String sqlKind,
            String sqlTemplateOrFingerprint,
            long executionCount,
            double totalDurationMs,
            double p95DurationMs,
            int maxPerLeaseRepeat,
            int nPlusOneSuspectedLeases,
            String sqlFingerprint,
            int maxPerRequestRepeat,
            int nPlusOneSuspectedRequests
    ) {}

    public static String exportCapture(AnalyzedCapture analyzed) {
        Map<Long, String> routeByLease = new HashMap<>();
        for (var lease : analyzed.leases()) {
            if (lease.routeTemplate() != null) {
                routeByLease.put(lease.leaseId(), lease.routeTemplate());
            }
        }
        LockContentionView locks = LockCorrelationEngine.buildView(
                analyzed.run().lockPollIntervalMs(),
                analyzed.lockPollSamples(),
                analyzed.lockWaitEdges(),
                routeByLease);
        List<SqlSummaryRow> sqlRows = analyzed.sqlHotspots().stream()
                .map(MarkdownReportExporter::fromRecord)
                .toList();
        return exportCapture(analyzed.overview(), sqlRows, locks);
    }

    public static String exportCapture(CaptureOverview o, List<SqlSummaryRow> sqlRows, LockContentionView locks) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("# Scree Connection Pool Analysis — ").append(escapeMd(o.label())).append("\n\n");
        sb.append("- **Capture ID:** `").append(o.captureId()).append("`\n");
        sb.append("- **Status / Completeness:** `").append(o.status()).append("` / `").append(o.completeness()).append("`\n");
        if (o.poolName() != null) {
            sb.append("- **Pool:** `").append(escapeMd(o.poolName())).append("` (max=")
                    .append(o.maxPoolSize() == null ? "?" : o.maxPoolSize())
                    .append(", peak=").append(o.peakActiveLeases())
                    .append(", physical sessions=").append(o.observedPhysicalSessions()).append(")\n");
        }
        if (!o.warnings().isEmpty()) {
            sb.append("- **Warnings:** ").append(String.join(", ", o.warnings())).append("\n");
        }
        sb.append("\n## Key Metrics\n\n");
        sb.append("| Metric | Value |\n");
        sb.append("| --- | ---: |\n");
        sb.append("| Total Leases (Open at End) | ").append(o.totalLeases()).append(" (").append(o.openLeasesAtEnd()).append(") |\n");
        sb.append("| Acquire Wait P50 / P95 / P99 | ")
                .append(fmtMs(o.acquireWaitMs().p50())).append(" / ")
                .append(fmtMs(o.acquireWaitMs().p95())).append(" / ")
                .append(fmtMs(o.acquireWaitMs().p99())).append(" |\n");
        sb.append("| Failed Acquire Attempts | ").append(o.failedAcquireAttempts()).append(" |\n");
        sb.append("| Lease Hold P50 / P95 / P99 | ")
                .append(fmtMs(o.leaseDurationMs().p50())).append(" / ")
                .append(fmtMs(o.leaseDurationMs().p95())).append(" / ")
                .append(fmtMs(o.leaseDurationMs().p99())).append(" |\n");
        sb.append("| Lock Wait Observations | ").append(o.lockWaitObservations()).append(" |\n");
        sb.append("| N+1 Suspected Leases | ").append(o.nPlusOneSuspectedLeases()).append(" |\n");
        sb.append("| N+1 Suspected Requests | ").append(o.nPlusOneSuspectedRequests()).append(" |\n");
        sb.append("| OSIV Extended Leases (SQL after TX) | ").append(o.osivExtendedLeases()).append(" |\n");
        sb.append("| Post-TX Idle Holds (no SQL) | ").append(o.postTxIdleHoldLeases()).append(" |\n");
        sb.append("| Requests Holding Several Connections | ").append(o.concurrentLeaseRequests()).append(" |\n");
        sb.append("| External Calls inside a TX | ").append(o.externalIoInTxCalls()).append(" |\n");
        sb.append("| Requests Borrowing Repeatedly (>= ")
                .append(ConnectionUsageAnalyzer.REPEATED_ACQUIRE_THRESHOLD).append(") | ")
                .append(o.repeatedAcquireRequests()).append(" |\n");

        if (!o.connectionWarnings().isEmpty()) {
            sb.append("\n## Connection Usage Warnings\n\n");
            sb.append("| Pattern | Route | Requests | Max/Req | Remote Calls | Sample Lease |\n");
            sb.append("| --- | --- | ---: | ---: | --- | ---: |\n");
            for (ConnectionWarning w : o.connectionWarnings()) {
                sb.append("| `").append(w.type()).append("` | `")
                        .append(w.route() == null ? "—" : escapeMd(w.route())).append("` | ")
                        .append(w.requestCount()).append(" | ")
                        .append(w.maxPerRequest()).append(" | ")
                        .append(w.target() == null ? "—" : "`" + escapeMd(w.target()) + "` x" + w.callCount()
                                + ", " + fmtMs(w.totalCallMs())).append(" | ")
                        .append(w.sampleLeaseId() == null ? "—" : "#" + w.sampleLeaseId()).append(" |\n");
            }
        }

        sb.append("\n## Exclusive Lease Time Attribution (100%)\n\n");
        sb.append("| Category | Total Time | Share |\n");
        sb.append("| --- | ---: | ---: |\n");
        for (AttributionBreakdown b : o.attributionBreakdown()) {
            if (b.totalNanos() == 0 && b.ratio() == 0.0) {
                continue;
            }
            sb.append("| `").append(b.category().name()).append("` | ")
                    .append(fmtMs(b.totalNanos() / NANOS_PER_MS)).append(" | ")
                    .append(fmtPct(b.ratio())).append(" |\n");
        }

        if (locks != null && !locks.edges().isEmpty()) {
            sb.append("\n## Lock Contention\n\n");
            if (!locks.deadlockCycles().isEmpty()) {
                sb.append("> **POSSIBLE DEADLOCK (same poll):** ");
                for (int i = 0; i < locks.deadlockCycles().size(); i++) {
                    if (i > 0) sb.append(" | ");
                    List<String> cycle = locks.deadlockCycles().get(i);
                    sb.append(String.join(" -> ", cycle)).append(" -> ").append(cycle.getFirst());
                }
                sb.append("\n\n");
            }
            if (!locks.rootBlockerNodeIds().isEmpty()) {
                sb.append("- **Root Blockers (across polls):** ")
                        .append(String.join(", ", locks.rootBlockerNodeIds().stream().map(id -> "`" + id + "`").toList()))
                        .append("\n");
            }
            sb.append("- **Poll Samples:** ").append(locks.polling().sampleCount())
                    .append(" (POLL_GAP: ").append(locks.polling().pollGaps().size()).append(")\n\n");
            sb.append("| Waiter | Blocker | Target | Samples |\n");
            sb.append("| --- | --- | --- | ---: |\n");
            for (var edge : locks.edges()) {
                String target = (edge.lockTable() == null ? "—" : edge.lockTable()) + "."
                        + (edge.lockIndex() == null ? "*" : edge.lockIndex()) + " "
                        + (edge.lockMode() == null ? "" : edge.lockMode());
                sb.append("| `").append(edge.waiterNodeId()).append("` | `").append(edge.blockerNodeId())
                        .append("` | `").append(escapeMd(target.trim())).append("` | ")
                        .append(edge.observedSamples()).append(" |\n");
            }
        }

        if (!o.topRoutes().isEmpty()) {
            sb.append("\n## Top Routes\n\n");
            sb.append("| Route | Requests | Leases/Req | P95 Wait | P95 Hold | SQL/Lease | SQL/Req |\n");
            sb.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: |\n");
            int count = Math.min(MAX_ROUTE_ROWS, o.topRoutes().size());
            for (int i = 0; i < count; i++) {
                RouteSummary r = o.topRoutes().get(i);
                sb.append("| `").append(escapeMd(r.httpMethod() + " " + r.route())).append("` | ")
                        .append(r.requestCount()).append(" | ")
                        .append(fmtNum(r.avgLeasesPerRequest())).append(" | ")
                        .append(fmtMs(r.p95AcquireWaitMs())).append(" | ")
                        .append(fmtMs(r.p95LeaseDurationMs())).append(" | ")
                        .append(fmtNum(r.avgSqlPerLease())).append(" | ")
                        .append(fmtNum(r.avgSqlPerRequest())).append(" |\n");
            }
        }

        if (sqlRows != null && !sqlRows.isEmpty()) {
            sb.append("\n## Top SQL Hotspots\n\n");
            sb.append("| Kind | Fingerprint | SQL Template | Count | Total | P95 | Max/Lease | Max/Req | N+1 Leases | N+1 Reqs |\n");
            sb.append("| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |\n");
            int count = Math.min(MAX_SQL_ROWS, sqlRows.size());
            for (int i = 0; i < count; i++) {
                SqlSummaryRow s = sqlRows.get(i);
                sb.append("| `").append(escapeMd(s.sqlKind())).append("` | `")
                        .append(shortFingerprint(s.sqlFingerprint())).append("` | `")
                        .append(escapeMd(truncate(s.sqlTemplateOrFingerprint(), 90))).append("` | ")
                        .append(s.executionCount()).append(" | ")
                        .append(fmtMs(s.totalDurationMs())).append(" | ")
                        .append(fmtMs(s.p95DurationMs())).append(" | ")
                        .append(s.maxPerLeaseRepeat()).append(" | ")
                        .append(s.maxPerRequestRepeat()).append(" | ")
                        .append(s.nPlusOneSuspectedLeases()).append(" | ")
                        .append(s.nPlusOneSuspectedRequests()).append(" |\n");
            }
        }

        return sb.toString();
    }

    public static String exportCompare(CompareReport r) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("# Scree Before-After Comparison\n\n");
        sb.append("- **Base (Before):** ").append(escapeMd(r.base().label()))
                .append(" (`").append(r.base().captureId()).append("`, ").append(r.base().completeness()).append(")\n");
        sb.append("- **Target (After):** ").append(escapeMd(r.target().label()))
                .append(" (`").append(r.target().captureId()).append("`, ").append(r.target().completeness()).append(")\n\n");

        sb.append("## KPI Diff\n\n");
        sb.append("| Metric | Before | After | Delta |\n");
        sb.append("| --- | ---: | ---: | ---: |\n");
        appendMetricRow(sb, "P95 Acquire Wait", r.kpiDiff().p95AcquireWaitMs());
        appendMetricRow(sb, "P95 Lease Hold", r.kpiDiff().p95LeaseDurationMs());
        appendCountRow(sb, "Failed Acquires", r.kpiDiff().failedAcquireAttempts());
        appendCountRow(sb, "Lock Wait Observations", r.kpiDiff().lockWaitObservations());
        appendCountRow(sb, "N+1 Suspected Leases", r.kpiDiff().nPlusOneSuspectedLeases());
        appendCountRow(sb, "N+1 Suspected Requests", r.kpiDiff().nPlusOneSuspectedRequests());
        appendCountRow(sb, "OSIV Extended Leases", r.kpiDiff().osivExtendedLeases());
        appendCountRow(sb, "Post-TX Idle Holds", r.kpiDiff().postTxIdleHoldLeases());
        appendCountRow(sb, "Requests Holding Several Connections", r.kpiDiff().concurrentLeaseRequests());
        appendCountRow(sb, "External Calls inside a TX", r.kpiDiff().externalIoInTxCalls());
        appendCountRow(sb, "Requests Borrowing Repeatedly", r.kpiDiff().repeatedAcquireRequests());
        appendCountRow(sb, "Total Leases", r.kpiDiff().totalLeases());

        if (!r.attributionDiff().isEmpty()) {
            sb.append("\n## Attribution Share Diff\n\n");
            sb.append("| Category | Before | After |\n");
            sb.append("| --- | ---: | ---: |\n");
            for (AttributionDiff a : r.attributionDiff()) {
                if (a.baseTotalMs() == 0 && a.targetTotalMs() == 0) {
                    continue;
                }
                sb.append("| `").append(a.category().name()).append("` | ")
                        .append(fmtPct(a.baseRatio())).append(" (").append(fmtMs(a.baseTotalMs())).append(") | ")
                        .append(fmtPct(a.targetRatio())).append(" (").append(fmtMs(a.targetTotalMs())).append(") |\n");
            }
        }

        if (!r.routeDiffs().isEmpty()) {
            sb.append("\n## Route Diff\n\n");
            sb.append("| Route | P95 Hold (Before -> After) | SQL/Lease (Before -> After) | SQL/Req (Before -> After) |\n");
            sb.append("| --- | ---: | ---: | ---: |\n");
            int count = Math.min(MAX_ROUTE_ROWS, r.routeDiffs().size());
            for (int i = 0; i < count; i++) {
                RouteDiff rd = r.routeDiffs().get(i);
                sb.append("| `").append(escapeMd(rd.routeKey())).append("` | ")
                        .append(fmtMs(rd.baseP95LeaseMs())).append(" -> ").append(fmtMs(rd.targetP95LeaseMs())).append(" | ")
                        .append(fmtNum(rd.baseAvgSqlPerLease())).append(" -> ").append(fmtNum(rd.targetAvgSqlPerLease())).append(" | ")
                        .append(fmtNum(rd.baseAvgSqlPerRequest())).append(" -> ").append(fmtNum(rd.targetAvgSqlPerRequest())).append(" |\n");
            }
        }

        if (!r.sqlDiffs().isEmpty()) {
            sb.append("\n## SQL Fingerprint Diff\n\n");
            sb.append("| Status | Fingerprint | SQL Template | Mean ms | Calls / HTTP request | Count | Total Time |\n");
            sb.append("| --- | --- | --- | ---: | ---: | ---: | ---: |\n");
            int count = Math.min(MAX_SQL_ROWS, r.sqlDiffs().size());
            for (int i = 0; i < count; i++) {
                SqlDiff sd = r.sqlDiffs().get(i);
                String sql = sd.sqlTemplate() != null ? sd.sqlTemplate() : sd.sqlFingerprint();
                sb.append("| `").append(sd.status().name()).append("` | `")
                        .append(shortFingerprint(sd.sqlFingerprint())).append("` | `")
                        .append(escapeMd(truncate(sql, 80))).append("` | ")
                        .append(metric(sd.baseAvgMs())).append(" -> ").append(metric(sd.targetAvgMs())).append(" | ")
                        .append(metric(sd.baseCallsPerRequest())).append(" -> ").append(metric(sd.targetCallsPerRequest())).append(" | ")
                        .append(sd.baseCount()).append(" -> ").append(sd.targetCount()).append(" | ")
                        .append(fmtMs(sd.baseTotalMs())).append(" -> ").append(fmtMs(sd.targetTotalMs())).append(" |\n");
            }
        }
        return sb.toString();
    }

    public static String exportTextSummary(AnalyzedCapture analyzed) {
        CaptureOverview o = analyzed.overview();
        StringBuilder sb = new StringBuilder(512);
        sb.append("Scree Analysis: ").append(o.label()).append(" (").append(o.captureId()).append(")\n");
        sb.append("  Status       : ").append(o.status()).append(" / ").append(o.completeness()).append("\n");
        sb.append("  Pool         : ").append(o.poolName() == null ? "-" : o.poolName())
                .append(" (peak ").append(o.peakActiveLeases()).append(" / ")
                .append(o.maxPoolSize() == null ? "?" : o.maxPoolSize()).append(")\n");
        sb.append("  Leases       : ").append(o.totalLeases())
                .append(" (open=").append(o.openLeasesAtEnd()).append(")\n");
        sb.append("  Acquire Wait : P50=").append(fmtMs(o.acquireWaitMs().p50()))
                .append(" P95=").append(fmtMs(o.acquireWaitMs().p95()))
                .append(" P99=").append(fmtMs(o.acquireWaitMs().p99()))
                .append(" failed=").append(o.failedAcquireAttempts()).append("\n");
        sb.append("  Lease Hold   : P50=").append(fmtMs(o.leaseDurationMs().p50()))
                .append(" P95=").append(fmtMs(o.leaseDurationMs().p95()))
                .append(" P99=").append(fmtMs(o.leaseDurationMs().p99())).append("\n");
        sb.append("  Contention   : locks=").append(o.lockWaitObservations())
                .append(" nPlusOne=").append(o.nPlusOneSuspectedLeases())
                .append(" nPlusOneRequests=").append(o.nPlusOneSuspectedRequests())
                .append(" osiv=").append(o.osivExtendedLeases())
                .append(" postTxIdle=").append(o.postTxIdleHoldLeases()).append("\n");
        sb.append("  Pool Usage   : concurrentRequests=").append(o.concurrentLeaseRequests())
                .append(" externalCallsInTx=").append(o.externalIoInTxCalls())
                .append(" repeatedAcquireRequests=").append(o.repeatedAcquireRequests()).append("\n");
        if (!o.warnings().isEmpty()) {
            sb.append("  Warnings     : ").append(String.join(", ", o.warnings())).append("\n");
        }
        sb.append("  Attribution  :");
        for (AttributionBreakdown b : o.attributionBreakdown()) {
            if (b.totalNanos() > 0) {
                sb.append(" ").append(b.category().name()).append("=").append(fmtPct(b.ratio()));
            }
        }
        sb.append("\n");
        return sb.toString();
    }

    public static String exportTextCompare(CompareReport r) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("Scree Compare: ").append(r.base().label()).append(" -> ").append(r.target().label()).append("\n");
        sb.append("  P95 Acquire Wait : ").append(fmtMs(r.kpiDiff().p95AcquireWaitMs().base()))
                .append(" -> ").append(fmtMs(r.kpiDiff().p95AcquireWaitMs().target()))
                .append(" (").append(fmtDeltaMs(r.kpiDiff().p95AcquireWaitMs().delta())).append(")\n");
        sb.append("  P95 Lease Hold   : ").append(fmtMs(r.kpiDiff().p95LeaseDurationMs().base()))
                .append(" -> ").append(fmtMs(r.kpiDiff().p95LeaseDurationMs().target()))
                .append(" (").append(fmtDeltaMs(r.kpiDiff().p95LeaseDurationMs().delta())).append(")\n");
        sb.append("  Failed Acquires  : ").append(r.kpiDiff().failedAcquireAttempts().base())
                .append(" -> ").append(r.kpiDiff().failedAcquireAttempts().target()).append("\n");
        sb.append("  Lock Waits       : ").append(r.kpiDiff().lockWaitObservations().base())
                .append(" -> ").append(r.kpiDiff().lockWaitObservations().target()).append("\n");
        sb.append("  N+1 Leases       : ").append(r.kpiDiff().nPlusOneSuspectedLeases().base())
                .append(" -> ").append(r.kpiDiff().nPlusOneSuspectedLeases().target()).append("\n");
        sb.append("  OSIV Leases      : ").append(r.kpiDiff().osivExtendedLeases().base())
                .append(" -> ").append(r.kpiDiff().osivExtendedLeases().target()).append("\n");
        return sb.toString();
    }

    private static String metric(Double value) {
        return value == null ? "—" : String.format(java.util.Locale.ROOT, "%.3f", value);
    }

    private static SqlSummaryRow fromRecord(SqlHotspotRecord r) {
        return new SqlSummaryRow(
                r.sqlKind(),
                r.sqlTemplate() != null ? r.sqlTemplate() : r.sqlFingerprint(),
                r.executionCount(),
                r.totalDurationNanos() / NANOS_PER_MS,
                r.p95DurationNanos() / NANOS_PER_MS,
                r.maxPerLeaseRepeat(),
                r.nPlusOneSuspectedLeases(),
                r.sqlFingerprint(),
                r.maxPerRequestRepeat(),
                r.nPlusOneSuspectedRequests());
    }

    private static void appendMetricRow(StringBuilder sb, String name, MetricDelta d) {
        sb.append("| ").append(name).append(" | ")
                .append(fmtMs(d.base())).append(" | ")
                .append(fmtMs(d.target())).append(" | ")
                .append(fmtDeltaMs(d.delta())).append(" |\n");
    }

    private static void appendCountRow(StringBuilder sb, String name, CountDelta d) {
        String sign = d.delta() > 0 ? "+" : "";
        sb.append("| ").append(name).append(" | ")
                .append(d.base()).append(" | ")
                .append(d.target()).append(" | ")
                .append(sign).append(d.delta()).append(" |\n");
    }

    private static String fmtMs(double ms) {
        return String.format(Locale.ROOT, "%.2f ms", ms);
    }

    private static String fmtDeltaMs(double delta) {
        return String.format(Locale.ROOT, "%+.2f ms", delta);
    }

    private static String fmtPct(double ratio) {
        return String.format(Locale.ROOT, "%.1f%%", ratio * 100.0);
    }

    private static String fmtNum(double val) {
        return String.format(Locale.ROOT, "%.2f", val);
    }

    /** Long queries share the same visible prefix in reports, so each row also names its fingerprint. */
    private static String shortFingerprint(String fingerprint) {
        return fingerprint == null ? "-" : fingerprint.substring(0, Math.min(8, fingerprint.length()));
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String cleaned = s.replaceAll("\\s+", " ").trim();
        return cleaned.length() <= max ? cleaned : cleaned.substring(0, max - 1) + "…";
    }

    private static String escapeMd(String s) {
        if (s == null) return "";
        return s.replace("|", "\\|").replace("`", "'").replace("\n", " ").replace("\r", "");
    }
}
