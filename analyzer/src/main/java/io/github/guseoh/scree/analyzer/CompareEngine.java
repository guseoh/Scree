package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.AttributionBreakdown;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureOverview;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.RouteSummary;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.SqlHotspotRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;
import io.github.guseoh.scree.analyzer.model.CompareReport;
import io.github.guseoh.scree.analyzer.model.CompareReport.AttributionDiff;
import io.github.guseoh.scree.analyzer.model.CompareReport.CaptureRef;
import io.github.guseoh.scree.analyzer.model.CompareReport.CountDelta;
import io.github.guseoh.scree.analyzer.model.CompareReport.KpiDiff;
import io.github.guseoh.scree.analyzer.model.CompareReport.MetricDelta;
import io.github.guseoh.scree.analyzer.model.CompareReport.RouteDiff;
import io.github.guseoh.scree.analyzer.model.CompareReport.SqlDiff;
import io.github.guseoh.scree.analyzer.model.CompareReport.SqlDiffStatus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Computes Before-After quantitative deltas across KPIs, attributions, routes, and SQL fingerprints. */
public final class CompareEngine {
    private static final double NANOS_PER_MS = 1_000_000.0;

    private CompareEngine() {}

    public static CompareReport compare(AnalyzedCapture base, AnalyzedCapture target) {
        return compare(base.overview(), base.sqlHotspots(), target.overview(), target.sqlHotspots());
    }

    public static CompareReport compare(CaptureOverview baseOverview, List<SqlHotspotRecord> baseSql,
                                        CaptureOverview targetOverview, List<SqlHotspotRecord> targetSql) {
        CaptureRef baseRef = new CaptureRef(baseOverview.captureId(), baseOverview.label(), baseOverview.completeness());
        CaptureRef targetRef = new CaptureRef(targetOverview.captureId(), targetOverview.label(), targetOverview.completeness());

        KpiDiff kpiDiff = new KpiDiff(
                metricDelta(baseOverview.acquireWaitMs().p95(), targetOverview.acquireWaitMs().p95()),
                metricDelta(baseOverview.leaseDurationMs().p95(), targetOverview.leaseDurationMs().p95()),
                countDelta(baseOverview.failedAcquireAttempts(), targetOverview.failedAcquireAttempts()),
                countDelta(baseOverview.lockWaitObservations(), targetOverview.lockWaitObservations()),
                countDelta(baseOverview.totalLeases(), targetOverview.totalLeases()),
                countDelta(baseOverview.nPlusOneSuspectedLeases(), targetOverview.nPlusOneSuspectedLeases()),
                countDelta(baseOverview.osivExtendedLeases(), targetOverview.osivExtendedLeases()),
                countDelta(baseOverview.nPlusOneSuspectedRequests(), targetOverview.nPlusOneSuspectedRequests()),
                countDelta(baseOverview.postTxIdleHoldLeases(), targetOverview.postTxIdleHoldLeases()),
                countDelta(baseOverview.repeatedAcquireRequests(), targetOverview.repeatedAcquireRequests()),
                countDelta(baseOverview.concurrentLeaseRequests(), targetOverview.concurrentLeaseRequests()),
                countDelta(baseOverview.externalIoInTxCalls(), targetOverview.externalIoInTxCalls())
        );

        Map<AttributionCategory, AttributionBreakdown> baseAttr = toAttributionMap(baseOverview.attributionBreakdown());
        Map<AttributionCategory, AttributionBreakdown> targetAttr = toAttributionMap(targetOverview.attributionBreakdown());
        List<AttributionDiff> attributionDiffs = new ArrayList<>(AttributionCategory.values().length);
        for (AttributionCategory cat : AttributionCategory.values()) {
            AttributionBreakdown b = baseAttr.get(cat);
            AttributionBreakdown t = targetAttr.get(cat);
            attributionDiffs.add(new AttributionDiff(
                    cat,
                    b == null ? 0.0 : round4(b.ratio()),
                    t == null ? 0.0 : round4(t.ratio()),
                    b == null ? 0.0 : round2(b.totalNanos() / NANOS_PER_MS),
                    t == null ? 0.0 : round2(t.totalNanos() / NANOS_PER_MS)));
        }

        Map<String, RouteSummary> baseRoutes = toRouteMap(baseOverview.topRoutes());
        Map<String, RouteSummary> targetRoutes = toRouteMap(targetOverview.topRoutes());
        Set<String> allRouteKeys = new LinkedHashSet<>();
        allRouteKeys.addAll(baseRoutes.keySet());
        allRouteKeys.addAll(targetRoutes.keySet());
        List<RouteDiff> routeDiffs = new ArrayList<>(allRouteKeys.size());
        for (String key : allRouteKeys) {
            RouteSummary b = baseRoutes.get(key);
            RouteSummary t = targetRoutes.get(key);
            routeDiffs.add(new RouteDiff(
                    key,
                    b == null ? 0.0 : b.p95LeaseDurationMs(),
                    t == null ? 0.0 : t.p95LeaseDurationMs(),
                    b == null ? 0.0 : b.avgSqlPerLease(),
                    t == null ? 0.0 : t.avgSqlPerLease(),
                    b == null ? 0.0 : b.avgSqlPerRequest(),
                    t == null ? 0.0 : t.avgSqlPerRequest()));
        }

        Map<String, SqlHotspotRecord> baseSqlMap = toSqlMap(baseSql);
        Map<String, SqlHotspotRecord> targetSqlMap = toSqlMap(targetSql);
        Set<String> allFingerprints = new LinkedHashSet<>();
        allFingerprints.addAll(baseSqlMap.keySet());
        allFingerprints.addAll(targetSqlMap.keySet());
        List<SqlDiff> sqlDiffs = new ArrayList<>(allFingerprints.size());
        for (String fp : allFingerprints) {
            SqlHotspotRecord b = baseSqlMap.get(fp);
            SqlHotspotRecord t = targetSqlMap.get(fp);
            long baseCount = b == null ? 0L : b.executionCount();
            long targetCount = t == null ? 0L : t.executionCount();
            double baseMs = b == null ? 0.0 : round2(b.totalDurationNanos() / NANOS_PER_MS);
            double targetMs = t == null ? 0.0 : round2(t.totalDurationNanos() / NANOS_PER_MS);
            String template = t != null && t.sqlTemplate() != null ? t.sqlTemplate()
                    : (b != null ? b.sqlTemplate() : null);
            Double baseRate = callsPerRequest(baseCount, baseOverview.totalRequests());
            Double targetRate = callsPerRequest(targetCount, targetOverview.totalRequests());
            SqlDiffStatus status = classifySqlDiff(b, t, baseRate, targetRate);
            sqlDiffs.add(new SqlDiff(fp, template, status, baseCount, targetCount, baseMs, targetMs,
                    b == null ? null : b.avgDurationNanos() / NANOS_PER_MS,
                    t == null ? null : t.avgDurationNanos() / NANOS_PER_MS, baseRate, targetRate));
        }
        sqlDiffs.sort(Comparator.comparingDouble(
                (SqlDiff d) -> Math.abs(d.targetTotalMs() - d.baseTotalMs())).reversed());

        return new CompareReport(baseRef, targetRef, kpiDiff,
                List.copyOf(attributionDiffs), List.copyOf(routeDiffs), List.copyOf(sqlDiffs));
    }

    private static Double callsPerRequest(long count, long requests) {
        return requests == 0 ? null : (double) count / requests;
    }

    private static SqlDiffStatus classifySqlDiff(SqlHotspotRecord base, SqlHotspotRecord target,
                                                  Double baseRate, Double targetRate) {
        if (base != null && target == null) {
            return SqlDiffStatus.REMOVED_IN_TARGET;
        }
        if (base == null && target != null) {
            return SqlDiffStatus.NEW_IN_TARGET;
        }
        // Use per-execution latency first, then frequency relative to the observed request volume.
        double baseNanos = base.avgDurationNanos();
        double targetNanos = target.avgDurationNanos();
        if (targetNanos < baseNanos * 0.95) {
            return SqlDiffStatus.IMPROVED;
        }
        if (targetNanos > baseNanos * 1.05) {
            return SqlDiffStatus.REGRESSED;
        }
        if (baseRate != null && targetRate != null && targetRate < baseRate * 0.95) {
            return SqlDiffStatus.IMPROVED;
        }
        if (baseRate != null && targetRate != null && targetRate > baseRate * 1.05) {
            return SqlDiffStatus.REGRESSED;
        }
        return SqlDiffStatus.UNCHANGED;
    }

    private static MetricDelta metricDelta(double base, double target) {
        double delta = round2(target - base);
        Double ratio = base == 0.0 ? null : round4((target - base) / base);
        return new MetricDelta(round2(base), round2(target), delta, ratio);
    }

    private static CountDelta countDelta(long base, long target) {
        return new CountDelta(base, target, target - base);
    }

    private static Map<AttributionCategory, AttributionBreakdown> toAttributionMap(List<AttributionBreakdown> list) {
        Map<AttributionCategory, AttributionBreakdown> map = new EnumMap<>(AttributionCategory.class);
        if (list != null) {
            for (AttributionBreakdown item : list) {
                map.put(item.category(), item);
            }
        }
        return map;
    }

    private static Map<String, RouteSummary> toRouteMap(List<RouteSummary> list) {
        Map<String, RouteSummary> map = new LinkedHashMap<>();
        if (list != null) {
            for (RouteSummary r : list) {
                map.put(r.httpMethod() + " " + r.route(), r);
            }
        }
        return map;
    }

    private static Map<String, SqlHotspotRecord> toSqlMap(List<SqlHotspotRecord> list) {
        Map<String, SqlHotspotRecord> map = new LinkedHashMap<>();
        if (list != null) {
            for (SqlHotspotRecord s : list) {
                map.put(s.sqlFingerprint(), s);
            }
        }
        return map;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }
}
