package io.github.guseoh.scree.analyzer.model;

import java.util.List;

/** Quantitative Before-After comparison report between two capture runs. */
public record CompareReport(
        CaptureRef base,
        CaptureRef target,
        KpiDiff kpiDiff,
        List<AttributionDiff> attributionDiff,
        List<RouteDiff> routeDiffs,
        List<SqlDiff> sqlDiffs
) {
    public record CaptureRef(String captureId, String label, String completeness) {}

    public record MetricDelta(double base, double target, double delta, Double deltaRatio) {}

    public record CountDelta(long base, long target, long delta) {}

    public record KpiDiff(
            MetricDelta p95AcquireWaitMs,
            MetricDelta p95LeaseDurationMs,
            CountDelta failedAcquireAttempts,
            CountDelta lockWaitObservations,
            CountDelta totalLeases,
            CountDelta nPlusOneSuspectedLeases,
            CountDelta osivExtendedLeases,
            CountDelta nPlusOneSuspectedRequests,
            CountDelta postTxIdleHoldLeases,
            CountDelta repeatedAcquireRequests,
            CountDelta concurrentLeaseRequests,
            CountDelta externalIoInTxCalls
    ) {}

    public record AttributionDiff(
            AttributionCategory category,
            double baseRatio,
            double targetRatio,
            double baseTotalMs,
            double targetTotalMs
    ) {}

    public record RouteDiff(
            String routeKey,
            double baseP95LeaseMs,
            double targetP95LeaseMs,
            double baseAvgSqlPerLease,
            double targetAvgSqlPerLease,
            double baseAvgSqlPerRequest,
            double targetAvgSqlPerRequest
    ) {}

    public enum SqlDiffStatus {
        IMPROVED,
        REGRESSED,
        REMOVED_IN_TARGET,
        NEW_IN_TARGET,
        UNCHANGED
    }

    public record SqlDiff(
            String sqlFingerprint,
            String sqlTemplate,
            SqlDiffStatus status,
            long baseCount,
            long targetCount,
            double baseTotalMs,
            double targetTotalMs,
            Double baseAvgMs,
            Double targetAvgMs,
            Double baseCallsPerRequest,
            Double targetCallsPerRequest
    ) {}
}
