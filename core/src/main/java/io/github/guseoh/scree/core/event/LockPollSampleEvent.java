package io.github.guseoh.scree.core.event;

public record LockPollSampleEvent(
        int schemaVersion,
        String captureId,
        long eventId,
        String type,
        long startOffsetNanos,
        long endOffsetNanos,
        long durationNanos,
        long pollId,
        int waitRowCount,
        String outcome,
        SafeError error
) implements ScreeEvent {}
