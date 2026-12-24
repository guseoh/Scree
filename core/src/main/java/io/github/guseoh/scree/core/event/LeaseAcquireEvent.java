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
        SafeError error
) implements ScreeEvent {}
