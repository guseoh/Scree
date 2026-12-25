package io.github.guseoh.scree.server.http;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureOverview;
import io.github.guseoh.scree.server.store.StoreModels.LeaseDetailView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineView;

import java.util.LinkedHashMap;
import java.util.Map;

/** Shapes backend models into the exact JSON contracts specified in docs/design/api-contract.md. */
public final class ApiResponseMapper {
    private ApiResponseMapper() {}

    public static Map<String, Object> toOverviewPayload(CaptureOverview o) {
        Map<String, Object> pool = new LinkedHashMap<>();
        pool.put("poolName", o.poolName());
        pool.put("maxPoolSize", o.maxPoolSize());
        pool.put("peakActiveLeases", o.peakActiveLeases());
        pool.put("observedPhysicalSessions", o.observedPhysicalSessions());

        Map<String, Object> kpis = new LinkedHashMap<>();
        kpis.put("totalRequests", o.totalRequests());
        kpis.put("totalAcquireAttempts", o.totalAcquireAttempts());
        kpis.put("failedAcquireAttempts", o.failedAcquireAttempts());
        kpis.put("totalLeases", o.totalLeases());
        kpis.put("openLeasesAtEnd", o.openLeasesAtEnd());
        kpis.put("acquireWaitMs", o.acquireWaitMs());
        kpis.put("leaseDurationMs", o.leaseDurationMs());
        kpis.put("lockWaitObservations", o.lockWaitObservations());
        kpis.put("nPlusOneSuspectedLeases", o.nPlusOneSuspectedLeases());
        kpis.put("osivExtendedLeases", o.osivExtendedLeases());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("captureId", o.captureId());
        body.put("label", o.label());
        body.put("status", o.status());
        body.put("completeness", o.completeness());
        body.put("warnings", o.warnings());
        body.put("pool", pool);
        body.put("kpis", kpis);
        body.put("attributionBreakdown", o.attributionBreakdown());
        body.put("topRoutes", o.topRoutes());
        return body;
    }

    public static Map<String, Object> toTimelinePayload(TimelineView tv) {
        Map<String, Object> window = new LinkedHashMap<>();
        window.put("fromNanos", tv.fromNanos());
        window.put("toNanos", tv.toNanos());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("captureDurationNanos", tv.captureDurationNanos());
        body.put("window", window);
        body.put("truncated", tv.truncated());
        body.put("lanes", tv.lanes());
        body.put("failedAcquires", tv.failedAcquires());
        body.put("pollGaps", tv.pollGaps());
        return body;
    }

    public static Map<String, Object> toLeaseDetailPayload(LeaseDetailView detail) {
        long slicesSum = detail.slices().stream().mapToLong(s -> s.durationNanos()).sum();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("leaseId", detail.leaseId());
        body.put("acquireAttemptId", detail.acquireAttemptId());
        body.put("mysqlConnectionId", detail.mysqlConnectionId());
        body.put("mysqlSessionStatus", detail.mysqlSessionStatus());
        body.put("acquiredRequestId", detail.acquiredRequestId());
        body.put("acquiredTransactionId", detail.acquiredTransactionId());
        body.put("transaction", detail.transaction());
        body.put("routeTemplate", detail.routeTemplate());
        body.put("leaseStatus", detail.leaseStatus());
        body.put("hasOverlappingEvents", detail.hasOverlappingEvents());
        body.put("osivExtended", detail.osivExtended());
        body.put("hasLockWait", detail.hasLockWait());
        body.put("acquireWaitNanos", detail.acquireWaitNanos());
        body.put("startOffsetNanos", detail.startOffsetNanos());
        body.put("endOffsetNanos", detail.endOffsetNanos());
        body.put("durationNanos", detail.durationNanos());
        body.put("slicesSumNanos", slicesSum);
        body.put("slicesExactMatch", slicesSum == detail.durationNanos());
        body.put("slices", detail.slices());
        body.put("operations", detail.operations());
        body.put("lockWaitEdges", detail.lockWaitEdges());
        return body;
    }

    public static Map<String, Object> toErrorPayload(String errorCode, String message, Map<String, Object> details) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errorCode", errorCode);
        body.put("message", message);
        body.put("details", details == null ? Map.of() : details);
        return body;
    }
}
