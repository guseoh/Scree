package io.github.guseoh.scree.core.event;

public record JdbcExecuteEvent(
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
        String sqlFingerprint,
        String sqlTemplate,
        String sqlKind,
        String outcome,
        SafeError error
) implements ScreeEvent {}
