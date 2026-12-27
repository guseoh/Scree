package io.github.guseoh.scree.server.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.AttributionBreakdown;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.CaptureOverview;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.ConnectionWarning;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LockWaitEdgeRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.PercentileStats;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.RouteSummary;
import io.github.guseoh.scree.server.store.StoreModels.CaptureSummaryView;
import io.github.guseoh.scree.server.store.StoreModels.FailedAcquireView;
import io.github.guseoh.scree.server.store.StoreModels.LeaseDetailView;
import io.github.guseoh.scree.server.store.StoreModels.PollGapView;
import io.github.guseoh.scree.server.store.StoreModels.SqlHotspotView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineLaneView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineView;
import io.github.guseoh.scree.server.store.StoreModels.TransactionSummary;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * Strongly-typed immutable record DTOs for the REST API matching docs/design/api-contract.md.
 * Replaces untyped LinkedHashMap.put(...) response assembly across the HTTP layer.
 */
public final class ApiResponses {
    private ApiResponses() {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TargetStatusResponse(
            boolean connected,
            String controlBaseUrl,
            JsonNode status,
            String error
    ) {}

    public record CapturesListResponse(List<CaptureSummaryView> captures) {}

    public record DemoSeedResponse(List<CaptureSummaryView> captures) {}

    public record DeleteCaptureResponse(boolean deleted, String captureId) {}

    public record ReindexResponse(String captureId, String status, String completeness, int totalLeases) {}

    public record SqlHotspotsResponse(String sqlFingerprintMode, List<SqlHotspotView> hotspots) {}

    public record ErrorResponse(String errorCode, String message, Map<String, Object> details) {
        public static ErrorResponse of(String errorCode, String message) {
            return new ErrorResponse(errorCode, message, Map.of());
        }
    }

    public record OverviewResponse(
            String captureId,
            String label,
            String status,
            String completeness,
            List<String> warnings,
            PoolInfo pool,
            KpisInfo kpis,
            List<AttributionBreakdown> attributionBreakdown,
            List<RouteSummary> topRoutes,
            List<ConnectionWarning> connectionWarnings
    ) {
        public record PoolInfo(
                String poolName,
                Integer maxPoolSize,
                int peakActiveLeases,
                int observedPhysicalSessions
        ) {}

        public record KpisInfo(
                long totalRequests,
                long totalAcquireAttempts,
                long failedAcquireAttempts,
                long totalLeases,
                long openLeasesAtEnd,
                PercentileStats acquireWaitMs,
                PercentileStats leaseDurationMs,
                long lockWaitObservations,
                long nPlusOneSuspectedLeases,
                long osivExtendedLeases,
                long nPlusOneSuspectedRequests,
                long postTxIdleHoldLeases,
                long repeatedAcquireRequests,
                long concurrentLeaseRequests,
                long externalIoInTxCalls
        ) {}

        public static OverviewResponse from(CaptureOverview o) {
            return new OverviewResponse(
                    o.captureId(),
                    o.label(),
                    o.status(),
                    o.completeness(),
                    o.warnings(),
                    new PoolInfo(o.poolName(), o.maxPoolSize(), o.peakActiveLeases(), o.observedPhysicalSessions()),
                    new KpisInfo(
                            o.totalRequests(), o.totalAcquireAttempts(), o.failedAcquireAttempts(),
                            o.totalLeases(), o.openLeasesAtEnd(), o.acquireWaitMs(), o.leaseDurationMs(),
                            o.lockWaitObservations(), o.nPlusOneSuspectedLeases(), o.osivExtendedLeases(),
                            o.nPlusOneSuspectedRequests(), o.postTxIdleHoldLeases(),
                            o.repeatedAcquireRequests(), o.concurrentLeaseRequests(), o.externalIoInTxCalls()),
                    o.attributionBreakdown(),
                    o.topRoutes(),
                    o.connectionWarnings());
        }
    }

    public record TimelineResponse(
            long captureDurationNanos,
            TimeWindow window,
            boolean truncated,
            List<String> availablePools,
            List<TimelineLaneView> lanes,
            List<FailedAcquireView> failedAcquires,
            List<PollGapView> pollGaps
    ) {
        public record TimeWindow(long fromNanos, long toNanos) {}

        public static TimelineResponse from(TimelineView tv) {
            return new TimelineResponse(
                    tv.captureDurationNanos(),
                    new TimeWindow(tv.fromNanos(), tv.toNanos()),
                    tv.truncated(),
                    tv.availablePools(),
                    tv.lanes(),
                    tv.failedAcquires(),
                    tv.pollGaps());
        }
    }

    public record LeaseDetailResponse(
            long leaseId,
            long acquireAttemptId,
            Long mysqlConnectionId,
            String mysqlSessionStatus,
            Long acquiredRequestId,
            Long acquiredTransactionId,
            TransactionSummary transaction,
            String routeTemplate,
            String leaseStatus,
            boolean hasOverlappingEvents,
            boolean osivExtended,
            boolean hasLockWait,
            long acquireWaitNanos,
            long startOffsetNanos,
            long endOffsetNanos,
            long durationNanos,
            String callSite,
            long slicesSumNanos,
            boolean slicesExactMatch,
            List<LeaseTimeSliceRecord> slices,
            List<JdbcOperationRecord> operations,
            List<LockWaitEdgeRecord> lockWaitEdges,
            boolean postTxIdleHold
    ) {
        public static LeaseDetailResponse from(LeaseDetailView d) {
            long slicesSum = d.slices().stream().mapToLong(LeaseTimeSliceRecord::durationNanos).sum();
            return new LeaseDetailResponse(
                    d.leaseId(), d.acquireAttemptId(), d.mysqlConnectionId(), d.mysqlSessionStatus(),
                    d.acquiredRequestId(), d.acquiredTransactionId(), d.transaction(), d.routeTemplate(),
                    d.leaseStatus(), d.hasOverlappingEvents(), d.osivExtended(), d.hasLockWait(),
                    d.acquireWaitNanos(), d.startOffsetNanos(), d.endOffsetNanos(), d.durationNanos(),
                    d.callSite(), slicesSum, slicesSum == d.durationNanos(),
                    d.slices(), d.operations(), d.lockWaitEdges(), d.postTxIdleHold());
        }
    }
}
