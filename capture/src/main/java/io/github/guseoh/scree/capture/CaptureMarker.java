package io.github.guseoh.scree.capture;

import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

@Name("scree.CaptureClock")
@StackTrace(false)
final class CaptureMarker extends Event {
    String captureId;

    long offsetNanos;
    boolean closing;

    static void emit(String id, long originNanos, boolean closing) {
        var marker = new CaptureMarker();
        if (marker.isEnabled()) {
            marker.captureId = id;
            marker.closing = closing;
            marker.offsetNanos = System.nanoTime() - originNanos;
            marker.commit();
        }
    }
}
