package io.github.guseoh.scree.analyzer.model;

import java.util.List;

/** Complete offline analyzed representation of one capture run. */
public record AnalyzedCapture(
        CaptureRunRecord run,
        List<HttpRequestRecord> requests,
        List<TransactionRecord> transactions,
        List<PhysicalSessionRecord> physicalSessions,
        List<AcquireAttemptRecord> acquireAttempts,
        List<ConnectionLeaseRecord> leases,
        List<JdbcOperationRecord> jdbcOperations,
        List<LeaseTimeSliceRecord> timeSlices,
        List<SqlHotspotRecord> sqlHotspots,
        List<LockPollSampleRecord> lockPollSamples,
        List<LockWaitEdgeRecord> lockWaitEdges,
        List<Site> sites,
        CaptureOverview overview
) {
    public record Site(String kind, long sourceId, String frame) {}

    public record CaptureRunRecord(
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
            boolean writerFailed,
            boolean drainTimedOut,
            String sqlFingerprintMode,
            Integer lockPollIntervalMs,
            String poolName,
            Integer maxPoolSize,
            String mysqlServerVersion,
            long observationFailures,
            long sqlAnalysisFailures
    ) {}

    public record HttpRequestRecord(
            long requestId,
            String httpMethod,
            String routeTemplate,
            int httpStatus,
            String outcome,
            long jvmThreadId,
            long startOffsetNanos,
            long endOffsetNanos,
            long durationNanos,
            String errorClass
    ) {}

    public record TransactionRecord(
            long transactionId,
            Long requestId,
            String managerType,
            String outcome,
            boolean ambiguous,
            long startOffsetNanos,
            long endOffsetNanos,
            long durationNanos
    ) {}

    public record PhysicalSessionRecord(
            long mysqlConnectionId,
            int slotIndex,
            int leaseCount,
            long totalLeaseNanos
    ) {}

    public record AcquireAttemptRecord(
            long acquireAttemptId,
            Long requestId,
            Long transactionId,
            Long leaseId,
            String poolName,
            String outcome,
            String errorClass,
            String sqlState,
            Integer vendorCode,
            long startOffsetNanos,
            long endOffsetNanos,
            long waitDurationNanos
    ) {}

    public record ConnectionLeaseRecord(
            long leaseId,
            long acquireAttemptId,
            Long mysqlConnectionId,
            String mysqlSessionStatus,
            Long acquiredRequestId,
            Long acquiredTransactionId,
            String routeTemplate,
            String leaseStatus,
            boolean hasOverlappingEvents,
            boolean osivExtended,
            boolean hasLockWait,
            long startOffsetNanos,
            long endOffsetNanos,
            long durationNanos,
            String callSite,
            boolean postTxIdleHold
    ) {
        public ConnectionLeaseRecord(
                long leaseId,
                long acquireAttemptId,
                Long mysqlConnectionId,
                String mysqlSessionStatus,
                Long acquiredRequestId,
                Long acquiredTransactionId,
                String routeTemplate,
                String leaseStatus,
                boolean hasOverlappingEvents,
                boolean osivExtended,
                boolean hasLockWait,
                long startOffsetNanos,
                long endOffsetNanos,
                long durationNanos) {
            this(leaseId, acquireAttemptId, mysqlConnectionId, mysqlSessionStatus,
                    acquiredRequestId, acquiredTransactionId, routeTemplate, leaseStatus,
                    hasOverlappingEvents, osivExtended, hasLockWait,
                    startOffsetNanos, endOffsetNanos, durationNanos, null, false);
        }
    }

    public record JdbcOperationRecord(
            long eventId,
            long leaseId,
            Long requestId,
            Long transactionId,
            String sqlFingerprint,
            String sqlTemplate,
            String sqlKind,
            String category,
            String jdbcMethod,
            String rollbackScope,
            String outcome,
            String errorClass,
            String sqlState,
            Integer vendorCode,
            long startOffsetNanos,
            long endOffsetNanos,
            long durationNanos
    ) {}

    public record LeaseTimeSliceRecord(
            long leaseId,
            int sliceOrder,
            AttributionCategory attribution,
            Long sourceEventId,
            long startOffsetNanos,
            long endOffsetNanos,
            long durationNanos
    ) {}

    public record SqlHotspotRecord(
            String sqlFingerprint,
            String sqlTemplate,
            String sqlKind,
            long executionCount,
            long totalDurationNanos,
            double avgDurationNanos,
            long p95DurationNanos,
            int maxPerLeaseRepeat,
            int nPlusOneSuspectedLeases,
            List<String> affectedRoutes,
            List<Long> sampleLeaseIds,
            int maxPerRequestRepeat,
            int nPlusOneSuspectedRequests
    ) {}

    public record LockPollSampleRecord(
            long pollId,
            long startOffsetNanos,
            long endOffsetNanos,
            long durationNanos,
            int waitRowCount,
            boolean pollGapBefore,
            String outcome
    ) {}

    public record LockWaitEdgeRecord(
            long edgeId,
            long pollId,
            long waiterConnId,
            long blockerConnId,
            Long waiterThreadId,
            Long blockerThreadId,
            String waiterTrxId,
            String blockerTrxId,
            Long waiterLeaseId,
            Long blockerLeaseId,
            String waiterMappingStatus,
            String blockerMappingStatus,
            String lockSchema,
            String lockTable,
            String lockIndex,
            String lockType,
            String lockMode,
            String lockStatus
    ) {}

    public record PercentileStats(double p50, double p95, double p99, double max) {
        public static final PercentileStats ZERO = new PercentileStats(0.0, 0.0, 0.0, 0.0);
    }

    public record AttributionBreakdown(AttributionCategory category, long totalNanos, double ratio) {}

    public record RouteSummary(
            String httpMethod,
            String route,
            long requestCount,
            double avgLeasesPerRequest,
            double p95AcquireWaitMs,
            double p95LeaseDurationMs,
            double avgSqlPerLease,
            double avgSqlPerRequest
    ) {}

    public record CaptureOverview(
            String captureId,
            String label,
            String status,
            String completeness,
            List<String> warnings,
            String poolName,
            Integer maxPoolSize,
            int peakActiveLeases,
            int observedPhysicalSessions,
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
            List<AttributionBreakdown> attributionBreakdown,
            List<RouteSummary> topRoutes,
            long nPlusOneSuspectedRequests,
            long postTxIdleHoldLeases,
            long repeatedAcquireRequests,
            long concurrentLeaseRequests,
            long externalIoInTxCalls,
            List<ConnectionWarning> connectionWarnings
    ) {}

    /**
     * One risky pool usage pattern of one route. {@code maxPerRequest} is the worst request: leases borrowed,
     * leases held at once, or remote calls. The call fields are only set for remote calls inside a transaction.
     */
    public record ConnectionWarning(
            String type,
            String route,
            long requestCount,
            int maxPerRequest,
            Long sampleLeaseId,
            String target,
            long callCount,
            double totalCallMs
    ) {}
}
