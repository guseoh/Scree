package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.LockCorrelationEngine.LockContentionView;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.ConnectionLeaseRecord;
import io.github.guseoh.scree.core.event.LockPollSampleEvent;
import io.github.guseoh.scree.core.event.LockWaitObservedEvent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LockCorrelationEngineTest {
    private static final long MS = 1_000_000L;

    @Test
    void classifiesMatchedAmbiguousUnmatchedAndDetectsPollGaps() {
        // Conn 10: single lease [10, 200]ms -> MATCHED
        ConnectionLeaseRecord matchedLease = lease(1, 10, 10 * MS, 200 * MS, "POST /checkout");
        // Conn 20: two short leases inside poll window [48, 52]ms -> AMBIGUOUS
        ConnectionLeaseRecord shortA = lease(2, 20, 10 * MS, 49 * MS, "GET /fast");
        ConnectionLeaseRecord shortB = lease(3, 20, 50 * MS, 90 * MS, "GET /fast");

        Map<Long, List<ConnectionLeaseRecord>> bySession = Map.of(
                10L, List.of(matchedLease),
                20L, List.of(shortA, shortB)
        );

        List<LockPollSampleEvent> polls = List.of(
                new LockPollSampleEvent(2, "c1", 1, "LOCK_POLL_SAMPLE", 48 * MS, 52 * MS, 4 * MS, 1, 2, "SUCCESS", null),
                // Gap of 150ms (> 2 * 50ms) -> pollGapBefore = true
                new LockPollSampleEvent(2, "c1", 2, "LOCK_POLL_SAMPLE", 202 * MS, 204 * MS, 2 * MS, 2, 0, "FAILURE", null)
        );
        List<LockWaitObservedEvent> waits = List.of(
                new LockWaitObservedEvent(2, "c1", 3, "LOCK_WAIT_OBSERVED", 48 * MS, 52 * MS, 4 * MS,
                        1, 10L, 20L, 101L, 102L, "t1", "t2", "shop", "stock", "PRIMARY", "RECORD", "X", "WAITING"),
                new LockWaitObservedEvent(2, "c1", 4, "LOCK_WAIT_OBSERVED", 48 * MS, 52 * MS, 4 * MS,
                        1, 10L, 99L, 101L, 199L, "t1", "t9", "shop", "stock", "PRIMARY", "RECORD", "X", "WAITING")
        );

        var result = LockCorrelationEngine.correlate(polls, waits, bySession, 50);
        assertEquals(2, result.pollSamples().size());
        assertFalse(result.pollSamples().get(0).pollGapBefore());
        assertTrue(result.pollSamples().get(1).pollGapBefore());
        assertTrue(result.contendedLeaseIds().contains(1L));

        assertEquals("MATCHED", result.lockEdges().get(0).waiterMappingStatus());
        assertEquals(1L, result.lockEdges().get(0).waiterLeaseId());
        assertEquals("AMBIGUOUS", result.lockEdges().get(0).blockerMappingStatus());
        assertNull(result.lockEdges().get(0).blockerLeaseId());
        assertEquals("UNMATCHED", result.lockEdges().get(1).blockerMappingStatus());

        LockContentionView view = LockCorrelationEngine.buildView(
                50, result.pollSamples(), result.lockEdges(), Map.of(1L, "POST /checkout"));
        assertTrue(view.polling().enabled());
        assertEquals(2, view.polling().sampleCount());
        assertEquals(1, view.polling().failedSampleCount());
        assertEquals(1, view.polling().pollGaps().size());
        assertEquals(52 * MS, view.polling().pollGaps().getFirst().fromNanos());
        assertEquals(202 * MS, view.polling().pollGaps().getFirst().toNanos());
        assertEquals(3, view.nodes().size()); // lease:1, ambiguous:20, session:99
        assertEquals(2, view.edges().size());
    }

    private static ConnectionLeaseRecord lease(long id, long connId, long start, long end, String route) {
        return new ConnectionLeaseRecord(id, id, connId, "AVAILABLE", id, id, route,
                "CLOSED", false, false, false, start, end, end - start);
    }
}
