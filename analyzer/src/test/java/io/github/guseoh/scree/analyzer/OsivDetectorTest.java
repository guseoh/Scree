package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.LeaseTimeSliceRecord;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OsivDetectorTest {
    private static final long MS = 1_000_000L;

    @Test
    void doesNotFalsePositiveOnMicrosecondCommitToCloseGap() {
        List<LeaseTimeSliceRecord> slices = List.of(
                new LeaseTimeSliceRecord(1L, 0, AttributionCategory.JDBC_COMMIT_ROLLBACK, 10L, 10 * MS, 12 * MS, 2 * MS),
                new LeaseTimeSliceRecord(1L, 1, AttributionCategory.NON_JDBC_RESIDUAL, null, 12 * MS, 12 * MS + 300_000L, 300_000L),
                new LeaseTimeSliceRecord(1L, 2, AttributionCategory.JDBC_OTHER, 11L, 12 * MS + 300_000L, 13 * MS, 700_000L)
        );
        assertEquals(OsivDetector.PostTxHold.NONE, OsivDetector.classify(12 * MS, slices, List.of()));
    }

    @Test
    void separatesIdleHoldFromSqlRunAfterTheTransaction() {
        List<LeaseTimeSliceRecord> unknownSlices = List.of(
                new LeaseTimeSliceRecord(1L, 0, AttributionCategory.UNKNOWN, null, 10 * MS, 20 * MS, 10 * MS)
        );
        assertEquals(OsivDetector.PostTxHold.IDLE, OsivDetector.classify(12 * MS, unknownSlices, List.of()));

        JdbcOperationRecord postTxSql = new JdbcOperationRecord(
                20L, 1L, 1L, null, "fp1", "SELECT * FROM lazy_items WHERE id = ?", "SELECT",
                "JDBC_EXECUTE", "executeQuery", null, "SUCCESS", null, null, null,
                13 * MS, 15 * MS, 2 * MS);
        assertEquals(OsivDetector.PostTxHold.SQL_AFTER_TX,
                OsivDetector.classify(12 * MS, unknownSlices, List.of(postTxSql)));
    }

    @Test
    void resolvesTxEndWhenConnectionWasAcquiredBeforeTransactionStarted() {
        JdbcOperationRecord txOp = new JdbcOperationRecord(
                10L, 1L, 1L, 77L, "fp1", "SELECT * FROM orders WHERE id = ?", "SELECT",
                "JDBC_EXECUTE", "executeQuery", null, "SUCCESS", null, null, null,
                5 * MS, 8 * MS, 3 * MS);
        JdbcOperationRecord postTxLazy = new JdbcOperationRecord(
                11L, 1L, 1L, null, "fp2", "SELECT * FROM items WHERE order_id = ?", "SELECT",
                "JDBC_EXECUTE", "executeQuery", null, "SUCCESS", null, null, null,
                25 * MS, 28 * MS, 3 * MS);
        Map<Long, Long> txEnds = Map.of(77L, 15 * MS);

        Long resolved = OsivDetector.resolveLastTxEndNanos(null, List.of(txOp, postTxLazy), txEnds);
        assertEquals(15 * MS, resolved);
        assertEquals(OsivDetector.PostTxHold.SQL_AFTER_TX,
                OsivDetector.classify(resolved, List.of(), List.of(txOp, postTxLazy)));
    }
}
