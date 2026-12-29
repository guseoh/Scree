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
        long drainTimeoutMillis,
        java.util.Map<String, Integer> poolLimits
) implements ScreeEvent {
    public CaptureStartEvent(int schemaVersion,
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
        long drainTimeoutMillis) {
        this(schemaVersion, captureId, eventId, type, startOffsetNanos, endOffsetNanos, durationNanos, label, tags, utcAnchor, javaVersion, screeVersion, poolName, maxPoolSize, sqlFingerprintMode, lockPollIntervalMs, bufferCapacity, drainTimeoutMillis, java.util.Map.of());
    }

    public CaptureStartEvent {
        poolLimits = poolLimits == null ? java.util.Map.of() : java.util.Map.copyOf(poolLimits);
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
