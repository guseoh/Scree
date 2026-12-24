package io.github.guseoh.scree.core.event;

public record TxBoundaryEvent(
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
        String managerType,
        String phase,
        String outcome,
        SafeError error
) implements ScreeEvent {}
