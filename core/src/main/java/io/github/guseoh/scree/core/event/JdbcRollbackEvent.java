package io.github.guseoh.scree.core.event;

public record JdbcRollbackEvent(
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
        String rollbackScope,
        Long acquiredRequestId,
        Long acquiredTransactionId,
        String outcome,
        SafeError error
) implements ScreeEvent {}
