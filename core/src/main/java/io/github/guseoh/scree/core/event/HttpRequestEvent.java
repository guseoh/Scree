package io.github.guseoh.scree.core.event;

public record HttpRequestEvent(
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
        String httpMethod,
        String route,
        int httpStatus, // 0 when the container has not exposed a final status
        String outcome,
        SafeError error
) implements ScreeEvent {}
