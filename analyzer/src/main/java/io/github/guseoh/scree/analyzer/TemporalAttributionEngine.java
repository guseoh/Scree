package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Sweep-line engine that partitions a lease interval [leaseStart, leaseEnd) into non-overlapping
 * exclusive slices whose durations strictly sum to (leaseEnd - leaseStart).
 * Overlapping intervals are marked UNKNOWN without double counting.
 */
public final class TemporalAttributionEngine {
    private TemporalAttributionEngine() {}

    public static AttributionResult attribute(long leaseId, long leaseStart, long leaseEnd,
                                              List<JdbcOperationRecord> operations, boolean captureComplete) {
        if (leaseEnd <= leaseStart) {
            return new AttributionResult(List.of(), false);
        }
        AttributionCategory gapCategory = captureComplete
                ? AttributionCategory.NON_JDBC_RESIDUAL
                : AttributionCategory.UNKNOWN;

        List<Span> clipped = new ArrayList<>();
        if (operations != null) {
            for (JdbcOperationRecord op : operations) {
                long s = Math.max(leaseStart, op.startOffsetNanos());
                long e = Math.min(leaseEnd, op.endOffsetNanos());
                if (e > s) {
                    clipped.add(new Span(s, e, mapCategory(op.category()), op.eventId()));
                }
            }
        }
        clipped.sort(Comparator.comparingLong(Span::start).thenComparingLong(Span::end));

        List<MutableSlice> built = new ArrayList<>();
        boolean hasOverlap = false;
        long cursor = leaseStart;

        for (Span span : clipped) {
            if (span.start() > cursor) {
                built.add(new MutableSlice(cursor, span.start(), gapCategory, null));
                cursor = span.start();
            }
            if (span.start() < cursor) {
                hasOverlap = true;
                long overlapEnd = Math.min(cursor, span.end());
                markOverlapUnknown(built, span.start(), overlapEnd);
                if (span.end() > cursor) {
                    built.add(new MutableSlice(cursor, span.end(), span.category(), span.eventId()));
                    cursor = span.end();
                }
            } else {
                built.add(new MutableSlice(span.start(), span.end(), span.category(), span.eventId()));
                cursor = span.end();
            }
        }

        if (cursor < leaseEnd) {
            built.add(new MutableSlice(cursor, leaseEnd, gapCategory, null));
        }

        List<LeaseTimeSliceRecord> slices = new ArrayList<>(built.size());
        int order = 0;
        for (MutableSlice slice : built) {
            if (slice.end <= slice.start) {
                continue;
            }
            if (slice.attribution == AttributionCategory.UNKNOWN && !slices.isEmpty()) {
                LeaseTimeSliceRecord prev = slices.getLast();
                if (prev.attribution() == AttributionCategory.UNKNOWN && prev.endOffsetNanos() == slice.start) {
                    slices.set(slices.size() - 1, new LeaseTimeSliceRecord(
                            leaseId, prev.sliceOrder(), AttributionCategory.UNKNOWN, null,
                            prev.startOffsetNanos(), slice.end, slice.end - prev.startOffsetNanos()));
                    continue;
                }
            }
            slices.add(new LeaseTimeSliceRecord(
                    leaseId, order++, slice.attribution, slice.sourceEventId,
                    slice.start, slice.end, slice.end - slice.start));
        }
        return new AttributionResult(List.copyOf(slices), hasOverlap);
    }

    /** Replaces the overlapping sub-interval [ovStart, ovEnd) with UNKNOWN without double counting. */
    private static void markOverlapUnknown(List<MutableSlice> built, long ovStart, long ovEnd) {
        if (ovEnd <= ovStart) {
            return;
        }
        List<MutableSlice> rewritten = new ArrayList<>(built.size() + 2);
        for (MutableSlice existing : built) {
            if (existing.end <= ovStart || existing.start >= ovEnd) {
                rewritten.add(existing);
                continue;
            }
            if (existing.start < ovStart) {
                rewritten.add(new MutableSlice(existing.start, ovStart, existing.attribution, existing.sourceEventId));
            }
            long midStart = Math.max(existing.start, ovStart);
            long midEnd = Math.min(existing.end, ovEnd);
            if (midEnd > midStart) {
                rewritten.add(new MutableSlice(midStart, midEnd, AttributionCategory.UNKNOWN, null));
            }
            if (existing.end > ovEnd) {
                rewritten.add(new MutableSlice(ovEnd, existing.end, existing.attribution, existing.sourceEventId));
            }
        }
        built.clear();
        built.addAll(rewritten);
    }

    private static AttributionCategory mapCategory(String eventType) {
        return switch (eventType) {
            case "JDBC_EXECUTE" -> AttributionCategory.JDBC_EXECUTE;
            case "JDBC_COMMIT", "JDBC_ROLLBACK" -> AttributionCategory.JDBC_COMMIT_ROLLBACK;
            case "EXTERNAL_IO" -> AttributionCategory.EXTERNAL_IO_OBSERVED;
            default -> AttributionCategory.JDBC_OTHER;
        };
    }

    private record Span(long start, long end, AttributionCategory category, Long eventId) {}

    private record MutableSlice(long start, long end, AttributionCategory attribution, Long sourceEventId) {}

    public record AttributionResult(List<LeaseTimeSliceRecord> slices, boolean hasOverlappingEvents) {}
}
