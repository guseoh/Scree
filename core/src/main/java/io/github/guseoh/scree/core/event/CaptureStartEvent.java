package io.github.guseoh.scree.core.event;

import java.util.List;

public record CaptureStartEvent(
        int schemaVersion,
        String captureId,
        long eventId,
        String type,
        long startOffsetNanos,
        long endOffsetNanos,
        long durationNanos,
        String label,
        List<String> tags,
        String utcAnchor,
        String javaVersion,
        String screeVersion,
        String poolName,
        Integer maxPoolSize,
        String sqlFingerprintMode,
        Integer lockPollIntervalMs,
        int bufferCapacity,
        long drainTimeoutMillis
) implements ScreeEvent {
    public CaptureStartEvent {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
