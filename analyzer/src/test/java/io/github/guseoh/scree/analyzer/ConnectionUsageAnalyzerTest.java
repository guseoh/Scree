package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.ConnectionUsageAnalyzer.ExternalCall;
import io.github.guseoh.scree.analyzer.ConnectionUsageAnalyzer.LeaseUse;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.ConnectionWarning;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConnectionUsageAnalyzerTest {
    private static final long MS = 1_000_000L;

    @Test
    void reportsRepeatedBorrowingFromTheThresholdAndKeepsTheWorstRequest() {
        List<LeaseUse> leases = new ArrayList<>();
        borrowInTurn(leases, 1L, "GET /reco", 38);
        borrowInTurn(leases, 2L, "GET /reco", 5);
        borrowInTurn(leases, 3L, "GET /few", 4);

        var result = ConnectionUsageAnalyzer.analyze(leases, List.of());
        assertEquals(2, result.repeatedAcquireRequests());
        assertEquals(0, result.concurrentLeaseRequests(), "back-to-back leases never overlap");
        assertEquals(List.of(new ConnectionWarning(
                "REPEATED_ACQUIRE", "GET /reco", 2, 38, 1L, null, 0L, 0.0)), result.warnings());
    }

    @Test
    void countsOverlapOnlyWithinOnePool() {
        var result = ConnectionUsageAnalyzer.analyze(List.of(
                new LeaseUse(1, 1L, "POST /nested", "main", 0, 100),
                new LeaseUse(2, 1L, "POST /nested", "main", 10, 50),
                new LeaseUse(3, 1L, "POST /nested", "main", 50, 90),
                new LeaseUse(4, 2L, "GET /replica", "main", 0, 100),
                new LeaseUse(5, 2L, "GET /replica", "replica", 10, 90),
                new LeaseUse(6, null, null, "main", 0, 100),
                new LeaseUse(7, null, null, "main", 0, 100)), List.of());
        assertEquals(1, result.concurrentLeaseRequests());
        assertEquals(List.of(new ConnectionWarning(
                "CONCURRENT_LEASES", "POST /nested", 1, 2, 2L, null, 0L, 0.0)), result.warnings());
    }

    @Test
    void groupsRemoteCallsInsideATransactionByHostAndCountsEachCallOnce() {
        var result = ConnectionUsageAnalyzer.analyze(List.of(), List.of(
                new ExternalCall(1, 1, 1L, 10L, "POST /pay", "pay.example/v1/orders/1 [200]", 20 * MS),
                new ExternalCall(1, 2, 1L, 10L, "POST /pay", "pay.example/v1/orders/1 [200]", 20 * MS),
                new ExternalCall(2, 3, 2L, 11L, "POST /pay", "pay.example/v1/orders/2 [200]", 80 * MS),
                new ExternalCall(3, 4, 3L, null, "GET /free", "mail.example/send [200]", 500 * MS)));
        assertEquals(2, result.externalIoInTxCalls());
        assertEquals(List.of(new ConnectionWarning(
                "EXTERNAL_IO_IN_TX", "POST /pay", 2, 1, 3L, "pay.example", 2, 100.0)), result.warnings());
        assertTrue(ConnectionUsageAnalyzer.analyze(List.of(), List.of()).warnings().isEmpty());
    }

    private static void borrowInTurn(List<LeaseUse> leases, long requestId, String route, int count) {
        for (int i = 0; i < count; i++) {
            leases.add(new LeaseUse(requestId * 100 - 99 + i, requestId, route, "main", i * 10L, i * 10L + 10));
        }
    }
}
