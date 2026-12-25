package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TemporalAttributionEngineTest {
    @Test
    void completeLeasePartitionsExclusivelyAndSumsExactlyToLeaseDuration() {
        List<JdbcOperationRecord> ops = List.of(
                op(1, 10, "JDBC_EXECUTE", 110, 210),
                op(2, 10, "JDBC_COMMIT", 410, 460),
                op(3, 10, "LEASE_RELEASE", 490, 500)
        );
        var result = TemporalAttributionEngine.attribute(10, 100, 500, ops, true);
        assertFalse(result.hasOverlappingEvents());
        long sum = result.slices().stream().mapToLong(LeaseTimeSliceRecord::durationNanos).sum();
        assertEquals(400L, sum);

        // Verify strict non-overlapping contiguous ordering
        for (int i = 1; i < result.slices().size(); i++) {
            assertEquals(result.slices().get(i - 1).endOffsetNanos(), result.slices().get(i).startOffsetNanos());
        }
        assertEquals(AttributionCategory.NON_JDBC_RESIDUAL, result.slices().get(0).attribution());
        assertEquals(AttributionCategory.JDBC_EXECUTE, result.slices().get(1).attribution());
        assertEquals(AttributionCategory.NON_JDBC_RESIDUAL, result.slices().get(2).attribution());
        assertEquals(AttributionCategory.JDBC_COMMIT_ROLLBACK, result.slices().get(3).attribution());
        assertEquals(AttributionCategory.NON_JDBC_RESIDUAL, result.slices().get(4).attribution());
        assertEquals(AttributionCategory.JDBC_OTHER, result.slices().get(5).attribution());
    }

    @Test
    void incompleteCaptureMarksGapsAsUnknownInsteadOfResidual() {
        List<JdbcOperationRecord> ops = List.of(op(1, 1, "JDBC_EXECUTE", 150, 200));
        var result = TemporalAttributionEngine.attribute(1, 100, 300, ops, false);
        assertEquals(200L, result.slices().stream().mapToLong(LeaseTimeSliceRecord::durationNanos).sum());
        assertEquals(AttributionCategory.UNKNOWN, result.slices().get(0).attribution());
        assertEquals(AttributionCategory.JDBC_EXECUTE, result.slices().get(1).attribution());
        assertEquals(AttributionCategory.UNKNOWN, result.slices().get(2).attribution());
    }

    @Test
    void overlappingIntervalsBecomeUnknownWithoutDoubleCounting() {
        List<JdbcOperationRecord> ops = List.of(
                op(1, 1, "JDBC_EXECUTE", 100, 250),
                op(2, 1, "JDBC_EXECUTE", 200, 320), // overlaps [200, 250)
                op(3, 1, "JDBC_OTHER", 120, 140)    // strictly inside first op -> overlaps [120, 140)
        );
        var result = TemporalAttributionEngine.attribute(1, 100, 400, ops, true);
        assertTrue(result.hasOverlappingEvents());
        assertEquals(300L, result.slices().stream().mapToLong(LeaseTimeSliceRecord::durationNanos).sum());
        long unknownNanos = result.slices().stream()
                .filter(s -> s.attribution() == AttributionCategory.UNKNOWN)
                .mapToLong(LeaseTimeSliceRecord::durationNanos)
                .sum();
        assertEquals(70L, unknownNanos); // [120, 140) + [200, 250)
    }

    @Test
    void clipsOperationsOutsideLeaseBounds() {
        List<JdbcOperationRecord> ops = List.of(
                op(1, 1, "JDBC_OTHER", 50, 120),
                op(2, 1, "LEASE_RELEASE", 280, 350)
        );
        var result = TemporalAttributionEngine.attribute(1, 100, 300, ops, true);
        assertFalse(result.hasOverlappingEvents());
        assertEquals(200L, result.slices().stream().mapToLong(LeaseTimeSliceRecord::durationNanos).sum());
        assertEquals(100L, result.slices().getFirst().startOffsetNanos());
        assertEquals(300L, result.slices().getLast().endOffsetNanos());
    }

    private static JdbcOperationRecord op(long eventId, long leaseId, String cat, long start, long end) {
        return new JdbcOperationRecord(
                eventId, leaseId, null, null, null, null, null,
                cat, "m", null, "SUCCESS", null, null, null, start, end, end - start);
    }
}
