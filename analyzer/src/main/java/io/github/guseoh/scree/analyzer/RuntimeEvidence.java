package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.core.event.LeaseAcquireEvent;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Supplemental overlaps only. Never adds JFR duration to exclusive lease attribution. */
public final class RuntimeEvidence {
    private RuntimeEvidence() {}
    private static final Set<String> LOCAL = Set.of("jdk.SocketRead", "jdk.SocketWrite", "jdk.FileRead",
            "jdk.FileWrite", "jdk.ThreadPark", "jdk.ThreadSleep", "jdk.JavaMonitorEnter");

    public record Report(String captureId, String completeness, boolean matchedRecording, List<Lease> leases) {}
    public record Lease(long leaseId, long nextCalls, long rows, long nextFailures, long nextNanos,
                        Map<String, Long> externalIoNanos, Map<String, Long> jfrOverlapNanos) {}

    private static final class Window {
        final long id, start, end;
        long calls, rows, failures, nanos;
        final Map<String, Long> io = new TreeMap<>(), jfr = new TreeMap<>();

        Window(long id, long start, long end) {
            this.id = id;
            this.start = start;
            this.end = end;
        }

        void overlap(Map<String, Long> totals, String kind, long from, long to) {
            long n = Math.min(end, to) - Math.max(start, from);
            if (n > 0) totals.merge(kind, n, Long::sum);
        }

        Lease result() { return new Lease(id, calls, rows, failures, nanos, io, jfr); }
    }

    // JFR ticks may advance at a different rate than nanoTime in a VM.
    record Anchor(Instant instant, long nanos) {}
    record Clock(Anchor start, Anchor end) {
        Clock {
            if (start == null || end == null || !start.instant.isBefore(end.instant) || start.nanos >= end.nanos) {
                throw new IllegalArgumentException("Need both matching scree.CaptureClock events");
            }
        }

        long offset(Instant time) {
            double fraction = (double) Duration.between(start.instant, time).toNanos()
                    / Duration.between(start.instant, end.instant).toNanos();
            return start.nanos + Math.round(fraction * (end.nanos - start.nanos));
        }
    }

    private static Clock recordingClock(Path recording, String captureId) throws IOException {
        Anchor start = null, end = null;
        try (var file = new RecordingFile(recording)) {
            while (file.hasMoreEvents()) {
                var event = file.readEvent();
                if ("scree.CaptureClock".equals(event.getEventType().getName())
                        && captureId.equals(event.getString("captureId"))) {
                    var point = new Anchor(event.getStartTime(), event.getLong("offsetNanos"));
                    if (event.getBoolean("closing")) end = point;
                    else start = point;
                    if (start != null && end != null) break;
                }
            }
        }
        return new Clock(start, end);
    }

    public static Report analyze(Path events, Path recording) throws IOException {
        var accumulator = CaptureAnalyzer.newAccumulator();
        Map<Long, Long> threads = new HashMap<>();
        try (var reader = Files.newBufferedReader(events)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                var event = JsonlEventParser.parseLine(line);
                accumulator.accept(event);
                if (event instanceof LeaseAcquireEvent a && a.leaseId() != null) {
                    threads.put(a.leaseId(), a.jvmThreadId());
                }
            }
        }
        var capture = accumulator.finish();
        var run = capture.run();
        Map<Long, Window> windows = new TreeMap<>();
        Map<Long, List<Window>> byThread = new HashMap<>();
        for (var lease : capture.leases()) {
            var w = new Window(lease.leaseId(), lease.startOffsetNanos(), lease.endOffsetNanos());
            windows.put(w.id, w);
            byThread.computeIfAbsent(threads.get(w.id), ignored -> new ArrayList<>()).add(w);
        }
        for (var op : capture.jdbcOperations()) {
            var w = windows.get(op.leaseId());
            if (w == null) continue;
            if ("EXTERNAL_IO".equals(op.category())) {
                w.overlap(w.io, Objects.toString(op.sqlKind(), "HTTP"), op.startOffsetNanos(), op.endOffsetNanos());
            } else if ("JDBC_OTHER".equals(op.category()) && op.jdbcMethod() != null
                    && op.jdbcMethod().startsWith("ResultSet.next")) {
                w.calls++;
                w.nanos += op.durationNanos();
                if ("ResultSet.next.row".equals(op.jdbcMethod())) w.rows++;
                if ("FAILURE".equals(op.outcome())) w.failures++;
            }
        }
        if (recording != null) {
            Clock clock = recordingClock(recording, run.captureId());
            try (var file = new RecordingFile(recording)) {
                while (file.hasMoreEvents()) {
                    var event = file.readEvent();
                    String kind = event.getEventType().getName();
                    Collection<Window> candidates;
                    if ("jdk.GCPhasePause".equals(kind)) candidates = windows.values();
                    else if (LOCAL.contains(kind) && event.getThread() != null) {
                        candidates = byThread.get(event.getThread().getJavaThreadId());
                    } else continue;
                    if (candidates == null || event.getDuration().isZero()) continue;
                    long from = clock.offset(event.getStartTime());
                    long to = clock.offset(event.getEndTime());
                    for (var w : candidates) w.overlap(w.jfr, kind, from, to);
                }
            }
        }
        return new Report(run.captureId(), run.completeness(), recording != null,
                windows.values().stream().map(Window::result).toList());
    }
}
