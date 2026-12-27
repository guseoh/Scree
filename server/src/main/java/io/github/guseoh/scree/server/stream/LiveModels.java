package io.github.guseoh.scree.server.stream;

import io.github.guseoh.scree.server.store.StoreModels.PollGapView;
import io.github.guseoh.scree.server.store.StoreModels.TimelineSliceView;

import java.util.List;

/** WebSocket streaming message DTOs matching docs/design/api-contract.md section 3. */
public final class LiveModels {
    private LiveModels() {}

    public record LiveWindowNanos(long from, long to) {}

    public record LiveKpis(
            long elapsedMs,
            int activeLeases,
            Integer maxPoolSize,
            long observedEvents,
            long droppedEvents,
            double recentAcquireP95Ms,
            double recentLeaseP95Ms,
            int failedAcquiresDelta,
            int lockWaitsDelta
    ) {}

    public record LiveLeaseItem(
            long leaseId,
            long mysqlConnectionId,
            long acquireStartNanos,
            long startOffsetNanos,
            long endOffsetNanos,
            String route,
            boolean hasLockWait,
            boolean osivExtended,
            Long txEndOffsetNanos,
            List<TimelineSliceView> slices,
            boolean postTxIdleHold
    ) {}

    public record LiveFailedAcquireItem(
            long acquireAttemptId,
            Long requestId,
            String route,
            long startOffsetNanos,
            long endOffsetNanos,
            String errorClass
    ) {}

    public record LiveLockEdgeItem(
            long pollId,
            long waiterConnId,
            long blockerConnId,
            String lockTable,
            String lockMode
    ) {}

    public record LiveSnapshotMessage(
            String type,
            String captureId,
            long seq,
            String status,
            String completeness,
            String label,
            String poolName,
            Integer maxPoolSize,
            LiveKpis kpis,
            List<LiveLeaseItem> recentLeases,
            List<LiveFailedAcquireItem> recentFailedAcquires,
            List<PollGapView> pollGaps
    ) {
        public static LiveSnapshotMessage of(
                String captureId, long seq, String status, String completeness,
                String label, String poolName, Integer maxPoolSize, LiveKpis kpis,
                List<LiveLeaseItem> recentLeases, List<LiveFailedAcquireItem> recentFailedAcquires,
                List<PollGapView> pollGaps) {
            return new LiveSnapshotMessage("SNAPSHOT", captureId, seq, status, completeness,
                    label, poolName, maxPoolSize, kpis, recentLeases, recentFailedAcquires, pollGaps);
        }
    }

    public record LiveTickMessage(
            String type,
            String captureId,
            long seq,
            LiveWindowNanos windowNanos,
            LiveKpis kpis,
            List<LiveLeaseItem> newLeases,
            List<LiveFailedAcquireItem> newFailedAcquires,
            List<LiveLockEdgeItem> newLockEdges,
            List<PollGapView> pollGaps
    ) {
        public static LiveTickMessage of(
                String captureId, long seq, LiveWindowNanos windowNanos, LiveKpis kpis,
                List<LiveLeaseItem> newLeases, List<LiveFailedAcquireItem> newFailedAcquires,
                List<LiveLockEdgeItem> newLockEdges, List<PollGapView> pollGaps) {
            return new LiveTickMessage("LIVE_TICK", captureId, seq, windowNanos, kpis,
                    newLeases, newFailedAcquires, newLockEdges, pollGaps);
        }
    }

    public record LiveAlertMessage(
            String type,
            String captureId,
            long seq,
            String severity,
            String code,
            String message,
            long atOffsetNanos
    ) {
        public static LiveAlertMessage of(
                String captureId, long seq, String severity, String code,
                String message, long atOffsetNanos) {
            return new LiveAlertMessage("ALERT", captureId, seq, severity, code, message, atOffsetNanos);
        }
    }

    public record CaptureCompletedSummary(
            long observedEvents,
            long writtenEvents,
            long droppedEvents,
            long openLeases
    ) {}

    public record CaptureCompletedMessage(
            String type,
            String captureId,
            long seq,
            String completeness,
            CaptureCompletedSummary summary
    ) {
        public static CaptureCompletedMessage completed(
                String captureId, long seq, String completeness, CaptureCompletedSummary summary) {
            return new CaptureCompletedMessage("CAPTURE_COMPLETED", captureId, seq, completeness, summary);
        }

        public static CaptureCompletedMessage failed(
                String captureId, long seq, String completeness, CaptureCompletedSummary summary) {
            return new CaptureCompletedMessage("CAPTURE_FAILED", captureId, seq, completeness, summary);
        }
    }
}
