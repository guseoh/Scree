package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.SqlFingerprintMode;

import java.time.Duration;
import java.util.List;

/** Immutable configuration for a single capture session. */
public record CaptureConfig(
        String label,
        List<String> tags,
        int capacity,
        Duration drainTimeout,
        Duration flushInterval,
        int flushBatchSize,
        SqlFingerprintMode sqlFingerprintMode,
        String poolName,
        Integer maxPoolSize,
        Integer lockPollIntervalMs,
        java.util.Map<String, Integer> poolLimits
) {
    public CaptureConfig(String label,
        List<String> tags,
        int capacity,
        Duration drainTimeout,
        Duration flushInterval,
        int flushBatchSize,
        SqlFingerprintMode sqlFingerprintMode,
        String poolName,
        Integer maxPoolSize,
        Integer lockPollIntervalMs) {
        this(label, tags, capacity, drainTimeout, flushInterval, flushBatchSize, sqlFingerprintMode, poolName, maxPoolSize, lockPollIntervalMs, java.util.Map.of());
    }

    public static final int DEFAULT_CAPACITY = 16_384;
    public static final Duration DEFAULT_DRAIN_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration DEFAULT_FLUSH_INTERVAL = Duration.ofMillis(150);
    public static final int DEFAULT_FLUSH_BATCH_SIZE = 256;

    public CaptureConfig {
        label = (label == null || label.isBlank()) ? "capture" : label.trim();
        poolLimits = poolLimits == null ? java.util.Map.of() : java.util.Map.copyOf(poolLimits);
        tags = tags == null ? List.of() : List.copyOf(tags);
        if (capacity < 1) {
            throw new IllegalArgumentException("Capture capacity must be positive");
        }
        if (drainTimeout == null || drainTimeout.isZero() || drainTimeout.isNegative()) {
            throw new IllegalArgumentException("Capture drain timeout must be positive");
        }
        if (flushInterval == null || flushInterval.isZero() || flushInterval.isNegative()) {
            throw new IllegalArgumentException("Capture flush interval must be positive");
        }
        if (flushBatchSize < 1) {
            throw new IllegalArgumentException("Capture flush batch size must be positive");
        }
        sqlFingerprintMode = sqlFingerprintMode == null ? SqlFingerprintMode.NORMALIZED : sqlFingerprintMode;
    }

    public static CaptureConfig defaults(String label, int capacity, Duration drainTimeout) {
        return new CaptureConfig(label, List.of(), capacity, drainTimeout,
                DEFAULT_FLUSH_INTERVAL, DEFAULT_FLUSH_BATCH_SIZE,
                SqlFingerprintMode.NORMALIZED, null, null, null);
    }

    public static CaptureConfig of(int capacity, Duration drainTimeout) {
        return defaults("capture", capacity, drainTimeout);
    }
}
