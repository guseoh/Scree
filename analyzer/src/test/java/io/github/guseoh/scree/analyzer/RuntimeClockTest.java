package io.github.guseoh.scree.analyzer;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeClockTest {
    @Test
    void correctsRateAndOriginAndRequiresBothMarkers() {
        Instant start = Instant.EPOCH;
        var first = new RuntimeEvidence.Anchor(start, 5_000_000);
        var last = new RuntimeEvidence.Anchor(start.plusMillis(450), 405_000_000);
        var clock = new RuntimeEvidence.Clock(first, last);
        assertEquals(205_000_000, clock.offset(start.plusMillis(225)));
        assertEquals(405_000_000, clock.offset(last.instant()));
        assertThrows(IllegalArgumentException.class, () -> new RuntimeEvidence.Clock(first, null));
        assertThrows(IllegalArgumentException.class, () -> new RuntimeEvidence.Clock(last, first));
    }
}
