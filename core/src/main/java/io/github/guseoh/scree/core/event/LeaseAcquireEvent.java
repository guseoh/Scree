package io.github.guseoh.scree.core.event;

public record LeaseAcquireEvent(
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
        long acquireAttemptId,
        Long leaseId,
        String outcome,
        String mysqlSessionStatus,
        Long mysqlConnectionId,
        SafeError error,
        String callSite
) implements ScreeEvent {
    public LeaseAcquireEvent(int schemaVersion,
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
        long acquireAttemptId,
        Long leaseId,
        String outcome,
        String mysqlSessionStatus,
        Long mysqlConnectionId,
        SafeError error) {
        this(schemaVersion, captureId, eventId, type, startOffsetNanos, endOffsetNanos, durationNanos, jvmThreadId, requestId, transactionId, poolName, acquireAttemptId, leaseId, outcome, mysqlSessionStatus, mysqlConnectionId, error, null);
    }
}
