package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;

import java.util.List;
import java.util.Map;

/**
 * Shared OSIV extension detector used by both CaptureAnalyzer and LiveTickAggregator.
 * Avoids false positives on microsecond Spring commit-to-close gaps while catching both
 * post-tx SQL execution and substantial post-tx non-JDBC residual/unknown holds.
 */
public final class OsivDetector {
    public static final long MIN_POST_TX_RESIDUAL_NANOS = 5_000_000L;

    private OsivDetector() {}

    /**
     * Resolves the latest terminal transaction timestamp associated with a lease, checking both
     * the transaction active at acquire time and any transaction observed on subsequent JDBC operations
     * (catching OSIV connections borrowed before @Transactional starts).
     */
    public static Long resolveLastTxEndNanos(Long acquiredTransactionId,
                                             List<JdbcOperationRecord> ops,
                                             Map<Long, Long> txTerminalNanos) {
        if (txTerminalNanos == null || txTerminalNanos.isEmpty()) {
            return null;
        }
        Long latest = acquiredTransactionId == null ? null : txTerminalNanos.get(acquiredTransactionId);
        if (ops != null) {
            for (JdbcOperationRecord op : ops) {
                Long txId = op.transactionId();
                if (txId != null) {
                    Long candidate = txTerminalNanos.get(txId);
                    if (candidate != null && (latest == null || candidate > latest)) {
                        latest = candidate;
                    }
                }
            }
        }
        return latest;
    }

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
