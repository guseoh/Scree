package io.github.guseoh.scree.core.event;

public record LeaseReleaseEvent(
        int schemaVersion,
        String captureId,
        long eventId,
        String type,
        long startOffsetNanos,
        long endOffsetNanos,
        long durationNanos,
        long jvmThreadId,
        Long requestId,
        Long transactionId,
        String poolName,
        long leaseId,
        String jdbcMethod,
        Long acquiredRequestId,
        Long acquiredTransactionId,
        String outcome,
        SafeError error,
        String callSite
) implements ScreeEvent {
    public LeaseReleaseEvent(
            int schemaVersion,
            String captureId,
            long eventId,
            String type,
            long startOffsetNanos,
            long endOffsetNanos,
            long durationNanos,
            long jvmThreadId,
            Long requestId,
            Long transactionId,
            String poolName,
            long leaseId,
            String jdbcMethod,
            Long acquiredRequestId,
            Long acquiredTransactionId,
            String outcome,
            SafeError error) {
        this(schemaVersion, captureId, eventId, type, startOffsetNanos, endOffsetNanos, durationNanos,
                jvmThreadId, requestId, transactionId, poolName, leaseId, jdbcMethod,
                acquiredRequestId, acquiredTransactionId, outcome, error, null);
    }
}
