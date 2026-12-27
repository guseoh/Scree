package io.github.guseoh.scree.server.store;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LockWaitEdgeRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;

import java.util.List;

/** Read/write DTOs exchanged through CaptureStore. */
public final class StoreModels {
    private StoreModels() {}

    public record IngestCheckpoint(String captureId, long byteOffset, long lastEventId, String updatedAt) {}

    public record CaptureSummaryView(
            String captureId,
            String label,
            List<String> tags,
            int schemaVersion,
            String utcAnchor,
            long durationNanos,
            String status,
            String completeness,
            long observedEvents,
            long writtenEvents,
            long droppedEvents,
            long openLeases,
            String sqlFingerprintMode,
            String poolName,
            Integer maxPoolSize,
            String eventsPath,
            String createdAt,
            String updatedAt
    ) {}

    public record TimelineSliceView(AttributionCategory category, long startOffsetNanos, long endOffsetNanos) {}

    public record TimelineLeaseView(
            long leaseId,
            long acquireAttemptId,
            long acquireStartNanos,
            long startOffsetNanos,
            long endOffsetNanos,
            String route,
            String poolName,
            Long requestId,
            Long transactionId,
            Long txEndOffsetNanos,
            String leaseStatus,
            boolean osivExtended,
            boolean hasLockWait,
            List<TimelineSliceView> slices,
            boolean postTxIdleHold
    ) {}

    public record TimelineLaneView(int slotIndex, long mysqlConnectionId, List<TimelineLeaseView> leases) {}

    public record FailedAcquireView(
            long acquireAttemptId,
            Long requestId,
            String route,
            long startOffsetNanos,
            long endOffsetNanos,
            String errorClass
    ) {}

    public record PollGapView(long fromNanos, long toNanos) {}

    public record TimelineView(
            long captureDurationNanos,
            long fromNanos,
            long toNanos,
            boolean truncated,
            List<String> availablePools,
            List<TimelineLaneView> lanes,
            List<FailedAcquireView> failedAcquires,
            List<PollGapView> pollGaps
    ) {}

    public record TransactionSummary(
            long transactionId,
            String managerType,
            String outcome,
            boolean ambiguous,
            long startOffsetNanos,
            long endOffsetNanos,
            long durationNanos
    ) {}

    public record LeaseDetailView(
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
            List<LeaseTimeSliceRecord> slices,
            List<JdbcOperationRecord> operations,
            List<LockWaitEdgeRecord> lockWaitEdges,
            boolean postTxIdleHold
    ) {}

    public record SqlHotspotView(
            String sqlFingerprint,
            String sqlKind,
            String sqlTemplate,
            long executionCount,
            double totalDurationMs,
            double avgDurationMs,
            double p95DurationMs,
            int maxPerLeaseRepeat,
            int nPlusOneSuspectedLeases,
            List<String> affectedRoutes,
            List<Long> sampleLeaseIds,
            int maxPerRequestRepeat,
            int nPlusOneSuspectedRequests
    ) {}
}
