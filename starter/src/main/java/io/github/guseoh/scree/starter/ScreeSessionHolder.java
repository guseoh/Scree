package io.github.guseoh.scree.starter;

import io.github.guseoh.scree.capture.CaptureSession;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Lock-free indirection between instrumented JDBC/HTTP/TX components and the active CaptureSession.
 * Avoids Spring BeanFactory lookups on the hot path and prevents circular bean initialization.
 */
public final class ScreeSessionHolder implements Supplier<CaptureSession> {
    private static final Supplier<CaptureSession> EMPTY = () -> null;

    private volatile Supplier<CaptureSession> delegate = EMPTY;
    private final AtomicBoolean primaryBound = new AtomicBoolean();

    @Override
    public CaptureSession get() {
        return delegate.get();
    }

    /** Binds the primary supplier (used for CaptureController, which takes priority over static sessions). */
    public void bind(Supplier<CaptureSession> supplier) {
        this.delegate = Objects.requireNonNull(supplier, "supplier");
        this.primaryBound.set(true);
    }

    /** Binds a fallback supplier (used for static CaptureSession) if no primary controller is bound. */
    public void bindIfAbsent(Supplier<CaptureSession> supplier) {
        Objects.requireNonNull(supplier, "supplier");
        if (!primaryBound.get() && delegate == EMPTY) {
            this.delegate = supplier;
        }
    }
}
