package io.github.guseoh.scree.core.event;

public record LockWaitObservedEvent(
        int schemaVersion,
        String captureId,
        long eventId,
        String type,
        long startOffsetNanos,
        long endOffsetNanos,
        long durationNanos,
        long pollId,
        long waiterConnId,
        long blockerConnId,
        Long waiterThreadId,
        Long blockerThreadId,
        String waiterTrxId,
        String blockerTrxId,
        String lockSchema,
        String lockTable,
        String lockIndex,
        String lockType,
        String lockMode,
        String lockStatus
) implements ScreeEvent {}
