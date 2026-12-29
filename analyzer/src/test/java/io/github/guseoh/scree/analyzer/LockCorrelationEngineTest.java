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
        assertEquals(List.of("ambiguous:20", "session:99"), view.rootBlockerNodeIds());
        assertTrue(view.deadlockCycles().isEmpty());
    }

    @Test
    void reversedWaitsInSeparatePollsAreNotACycle() {
        var polls = List.of(
                new LockPollSampleEvent(2, "c", 1, "LOCK_POLL_SAMPLE", 0, MS, MS, 1, 1, "SUCCESS", null),
                new LockPollSampleEvent(2, "c", 2, "LOCK_POLL_SAMPLE", 50 * MS, 51 * MS, MS, 2, 1, "SUCCESS", null));
        var waits = List.of(
                new LockWaitObservedEvent(2, "c", 3, "LOCK_WAIT_OBSERVED", 0, MS, MS,
                        1, 101L, 102L, 1L, 2L, "a", "b", "s", "t", "i", "RECORD", "X", "WAITING"),
                new LockWaitObservedEvent(2, "c", 4, "LOCK_WAIT_OBSERVED", 50 * MS, 51 * MS, MS,
                        2, 102L, 101L, 2L, 1L, "c", "d", "s", "t", "i", "RECORD", "X", "WAITING"));
        var result = LockCorrelationEngine.correlate(polls, waits, Map.of(), 50);
        var view = LockCorrelationEngine.buildView(50, result.pollSamples(), result.lockEdges(), Map.of());
        assertEquals(2, view.edges().size());
        assertEquals(List.of("session:102", "session:101"), view.rootBlockerNodeIds());
        assertTrue(view.deadlockCycles().isEmpty());
    }

    @Test
    void identifiesRootBlockersInChainAndDetectsDeadlockCycles() {
        // Chain: lease:3 -> lease:2 -> lease:1 (only lease:1 is root blocker)
        ConnectionLeaseRecord l1 = lease(1, 101, 0, 500 * MS, "POST /a");
        ConnectionLeaseRecord l2 = lease(2, 102, 0, 500 * MS, "POST /b");
        ConnectionLeaseRecord l3 = lease(3, 103, 0, 500 * MS, "POST /c");
        Map<Long, List<ConnectionLeaseRecord>> chainSessions = Map.of(
                101L, List.of(l1), 102L, List.of(l2), 103L, List.of(l3));
        List<LockPollSampleEvent> polls = List.of(
                new LockPollSampleEvent(2, "c1", 1, "LOCK_POLL_SAMPLE", 50 * MS, 52 * MS, 2 * MS, 1, 2, "SUCCESS", null));
        List<LockWaitObservedEvent> chainWaits = List.of(
                new LockWaitObservedEvent(2, "c1", 2, "LOCK_WAIT_OBSERVED", 50 * MS, 52 * MS, 2 * MS,
                        1, 102L, 101L, 1L, 2L, "t2", "t1", "s", "inv", "PRIMARY", "RECORD", "X", "WAITING"),
                new LockWaitObservedEvent(2, "c1", 3, "LOCK_WAIT_OBSERVED", 50 * MS, 52 * MS, 2 * MS,
                        1, 103L, 102L, 3L, 1L, "t3", "t2", "s", "inv", "PRIMARY", "RECORD", "X", "WAITING")
        );
        var chainRes = LockCorrelationEngine.correlate(polls, chainWaits, chainSessions, 50);
        LockContentionView chainView = LockCorrelationEngine.buildView(
                50, chainRes.pollSamples(), chainRes.lockEdges(), Map.of());
        assertEquals(List.of("lease:1"), chainView.rootBlockerNodeIds());
        assertTrue(chainView.deadlockCycles().isEmpty());

        // Deadlock cycle: lease:1 <-> lease:2
        List<LockWaitObservedEvent> deadlockWaits = List.of(
                new LockWaitObservedEvent(2, "c1", 4, "LOCK_WAIT_OBSERVED", 50 * MS, 52 * MS, 2 * MS,
                        1, 101L, 102L, 1L, 2L, "t1", "t2", "s", "inv", "PRIMARY", "RECORD", "X", "WAITING"),
                new LockWaitObservedEvent(2, "c1", 5, "LOCK_WAIT_OBSERVED", 50 * MS, 52 * MS, 2 * MS,
                        1, 102L, 101L, 2L, 1L, "t2", "t1", "s", "inv", "PRIMARY", "RECORD", "X", "WAITING")
        );
        var dlRes = LockCorrelationEngine.correlate(polls, deadlockWaits, chainSessions, 50);
        LockContentionView dlView = LockCorrelationEngine.buildView(
                50, dlRes.pollSamples(), dlRes.lockEdges(), Map.of());
        assertTrue(dlView.rootBlockerNodeIds().isEmpty());
        assertEquals(1, dlView.deadlockCycles().size());
        assertEquals(List.of("lease:1", "lease:2"), dlView.deadlockCycles().getFirst());
    }

    private static ConnectionLeaseRecord lease(long id, long connId, long start, long end, String route) {
        return new ConnectionLeaseRecord(id, id, connId, "AVAILABLE", id, id, route,
                "CLOSED", false, false, false, start, end, end - start);
    }
}
