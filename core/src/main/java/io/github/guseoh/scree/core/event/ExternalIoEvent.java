package io.github.guseoh.scree.core.event;

/** Observed outbound external I/O (e.g., HTTP client call) recorded for exclusive lease attribution. */
public record ExternalIoEvent(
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
        String ioType,
        String httpMethod,
        String targetHost,
        String targetPath,
        Integer httpStatus,
        String outcome,
        SafeError error
) implements ScreeEvent {}
