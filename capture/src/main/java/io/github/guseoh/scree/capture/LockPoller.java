package io.github.guseoh.scree.capture;

/**
 * SPI for database-specific lock contention pollers (MySQL Performance Schema, PostgreSQL pg_locks)
 * running on a dedicated monitoring connection outside the application connection pool.
 */
public interface LockPoller extends AutoCloseable {
    int intervalMs();

    void start();

    int pollOnce();

    @Override
    void close();

    @FunctionalInterface
    interface Factory {
        LockPoller create(CaptureSession capture, int intervalMs);
    }
}
