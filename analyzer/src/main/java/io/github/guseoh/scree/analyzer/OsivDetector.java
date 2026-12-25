package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;

import java.util.List;

/**
 * Shared OSIV extension detector used by both CaptureAnalyzer and LiveTickAggregator.
 * Avoids false positives on microsecond Spring commit-to-close gaps while catching both
 * post-tx SQL execution and substantial post-tx non-JDBC residual/unknown holds.
 */
public final class OsivDetector {
    public static final long MIN_POST_TX_RESIDUAL_NANOS = 5_000_000L;

    private OsivDetector() {}

    public static boolean isOsivExtended(Long txEndNanos,
                                         List<LeaseTimeSliceRecord> slices,
                                         List<JdbcOperationRecord> ops) {
        if (txEndNanos == null) {
            return false;
        }
        if (ops != null) {
            for (JdbcOperationRecord op : ops) {
                if ("JDBC_EXECUTE".equals(op.category())
                        && op.transactionId() == null
                        && op.startOffsetNanos() >= txEndNanos) {
                    return true;
                }
            }
        }
        if (slices != null) {
            long postTxGapNanos = 0L;
            for (LeaseTimeSliceRecord slice : slices) {
                if (slice.endOffsetNanos() <= txEndNanos) {
                    continue;
                }
                if (slice.attribution() == AttributionCategory.NON_JDBC_RESIDUAL
                        || slice.attribution() == AttributionCategory.UNKNOWN) {
                    long start = Math.max(slice.startOffsetNanos(), txEndNanos);
                    postTxGapNanos += Math.max(0L, slice.endOffsetNanos() - start);
                    if (postTxGapNanos >= MIN_POST_TX_RESIDUAL_NANOS) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
