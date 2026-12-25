package io.github.guseoh.scree.server.store;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.LeaseAcquireEvent;
import io.github.guseoh.scree.core.event.LeaseReleaseEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MultiPoolTimelineFilterTest {
    private static final long MS = 1_000_000L;

    @Test
    void listsAvailablePoolsAndFiltersTimelineByPoolName(@TempDir Path tempDir) {
        List<ScreeEvent> events = new ArrayList<>();
        long eid = 0;
        String cid = "cap-multipool";
        events.add(new CaptureStartEvent(2, cid, ++eid, "CAPTURE_START", 0, 0, 0,
                "multi-pool", List.of(), "2026-12-25T00:00:00Z", "25", "0.1.0",
                "pool-primary (+1)", 10, "NORMALIZED", null, 1024, 2000));

        // Lease 1 on pool-primary
        events.add(new LeaseAcquireEvent(2, cid, ++eid, "LEASE_ACQUIRE", 0, 5 * MS, 5 * MS,
                10, 1L, 100L, "pool-primary", 1L, 1L, "SUCCESS", "AVAILABLE", 101L, null));
        events.add(new JdbcExecuteEvent(2, cid, ++eid, "JDBC_EXECUTE", 6 * MS, 16 * MS, 10 * MS,
                10, 1L, 100L, "pool-primary", 1L, "executeUpdate", 1L, 100L,
                "fp-w", "UPDATE orders SET status = ?", "UPDATE", "SUCCESS", null));
        events.add(new LeaseReleaseEvent(2, cid, ++eid, "LEASE_RELEASE", 18 * MS, 20 * MS, 2 * MS,
                10, 1L, null, "pool-primary", 1L, "close", 1L, 100L, "SUCCESS", null));

        // Lease 2 on pool-replica
        events.add(new LeaseAcquireEvent(2, cid, ++eid, "LEASE_ACQUIRE", 25 * MS, 27 * MS, 2 * MS,
                11, 2L, 101L, "pool-replica", 2L, 2L, "SUCCESS", "AVAILABLE", 201L, null));
        events.add(new JdbcExecuteEvent(2, cid, ++eid, "JDBC_EXECUTE", 28 * MS, 38 * MS, 10 * MS,
                11, 2L, 101L, "pool-replica", 2L, "executeQuery", 2L, 101L,
                "fp-r", "SELECT * FROM orders WHERE id = ?", "SELECT", "SUCCESS", null));
        events.add(new LeaseReleaseEvent(2, cid, ++eid, "LEASE_RELEASE", 40 * MS, 42 * MS, 2 * MS,
                11, 2L, null, "pool-replica", 2L, "close", 2L, 101L, "SUCCESS", null));

        events.add(new CaptureEndEvent(2, cid, ++eid, "CAPTURE_END", 50 * MS, 51 * MS, MS,
                "COMPLETE", eid - 1, eid - 1, 0, 0, 0, 0, false, false));

        AnalyzedCapture analyzed = CaptureAnalyzer.analyze(events);
        try (SqliteCaptureStore store = new SqliteCaptureStore(tempDir.resolve("scree.db"))) {
            store.initialize();
            store.finalizeCapture(cid, analyzed, 100L, eid);

            var all = store.findTimeline(cid, null, null, null, null, false, 100).orElseThrow();
            assertEquals(List.of("pool-primary", "pool-replica"), all.availablePools());
            assertEquals(2, all.lanes().size());

            var replicaOnly = store.findTimeline(cid, null, null, null, "pool-replica", false, 100).orElseThrow();
            assertEquals(1, replicaOnly.lanes().size());
            assertEquals(1, replicaOnly.lanes().getFirst().leases().size());
            assertEquals("pool-replica", replicaOnly.lanes().getFirst().leases().getFirst().poolName());
            assertEquals(2L, replicaOnly.lanes().getFirst().leases().getFirst().leaseId());
        }
    }
}
