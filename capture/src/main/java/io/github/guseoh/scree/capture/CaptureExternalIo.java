package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.ExternalIoEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import java.util.Locale;
import java.util.concurrent.Callable;

/** Synchronous operations only. No host, payload, key or user-supplied label is collected. */
public final class CaptureExternalIo {
    public enum Kind { REDIS, GRPC, BROKER, OBJECT_STORAGE }

    private CaptureExternalIo() {}

    public static <T> T observe(CaptureController controller, Kind kind, Callable<T> action) throws Exception {
        return observe(controller.current(), kind, action);
    }

    public static <T> T observe(CaptureSession capture, Kind kind, Callable<T> action) throws Exception {
        var call = capture == null || kind == null ? null : capture.begin();
        if (call == null) return action.call();
        Throwable failure = null;
        try {
            return action.call();
        } catch (Throwable original) {
            failure = original;
            throw original;
        } finally {
            ExternalIoEvent event;
            try {
                long end = capture.now();
                event = new ExternalIoEvent(ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                        "EXTERNAL_IO", call.start(), end, end - call.start(), call.threadId(),
                        call.requestId(), call.transactionId(), kind.name(), "CALL",
                        kind.name().toLowerCase(Locale.ROOT), "", null,
                        failure == null ? "SUCCESS" : "FAILURE", CaptureSession.safeError(failure));
            } catch (Throwable ignored) {
                capture.abandon(call);
                event = null;
            }
            if (event != null) capture.record(call, event, 0);
        }
    }
}
