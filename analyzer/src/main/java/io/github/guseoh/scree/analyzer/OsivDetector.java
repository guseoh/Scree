package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;

import java.util.List;
import java.util.Map;

/**
 * Shared post-transaction hold classifier used by both CaptureAnalyzer and LiveTickAggregator.
 * SQL executed after the transaction ended is direct evidence of an extended session (OSIV).
 * A connection merely held for a while without SQL is reported separately: it can be OSIV without lazy loading,
 * but also a CPU or GC pause between commit and close, so it must not be labelled as OSIV.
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

    public static PostTxHold classify(Long txEndNanos,
                                      List<LeaseTimeSliceRecord> slices,
                                      List<JdbcOperationRecord> ops) {
        if (txEndNanos == null) {
            return PostTxHold.NONE;
        }
        if (ops != null) {
            for (JdbcOperationRecord op : ops) {
                if ("JDBC_EXECUTE".equals(op.category())
                        && op.transactionId() == null
                        && op.startOffsetNanos() >= txEndNanos) {
                    return PostTxHold.SQL_AFTER_TX;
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
                        return PostTxHold.IDLE;
                    }
                }
            }
        }
        return PostTxHold.NONE;
    }

    public enum PostTxHold {
        NONE,
        /** SQL ran on the lease after its transaction ended: OSIV extension. */
        SQL_AFTER_TX,
        /** The lease was only held after its transaction ended; no SQL ran. */
        IDLE
    }
}
