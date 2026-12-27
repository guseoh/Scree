package io.github.guseoh.scree.core.event;

public record CaptureEndEvent(
        int schemaVersion,
        String captureId,
        long eventId,
        String type,
        long startOffsetNanos,
        long endOffsetNanos,
        long durationNanos,
        String status,
        long observed,
        long written,
        long dropped,
        long unwritten,
        long openLeases,
        long inFlight,
        boolean writerFailed,
        boolean drainTimedOut,
        long observationFailures,
        long sqlAnalysisFailures
) implements ScreeEvent {
    public CaptureEndEvent(int schemaVersion, String captureId, long eventId, String type,
                           long startOffsetNanos, long endOffsetNanos, long durationNanos, String status,
                           long observed, long written, long dropped, long unwritten, long openLeases,
                           long inFlight, boolean writerFailed, boolean drainTimedOut) {
        this(schemaVersion, captureId, eventId, type, startOffsetNanos, endOffsetNanos, durationNanos, status,
                observed, written, dropped, unwritten, openLeases, inFlight, writerFailed, drainTimedOut, 0L, 0L);
    }
}
