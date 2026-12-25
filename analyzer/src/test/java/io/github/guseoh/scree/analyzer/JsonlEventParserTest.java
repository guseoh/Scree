package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.HttpRequestEvent;
import io.github.guseoh.scree.core.event.JdbcCommitEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.JdbcOtherEvent;
import io.github.guseoh.scree.core.event.JdbcRollbackEvent;
import io.github.guseoh.scree.core.event.LeaseAcquireEvent;
import io.github.guseoh.scree.core.event.LeaseReleaseEvent;
import io.github.guseoh.scree.core.event.LockPollSampleEvent;
import io.github.guseoh.scree.core.event.LockWaitObservedEvent;
import io.github.guseoh.scree.core.event.TxBoundaryEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JsonlEventParserTest {
    @Test
    void parsesAllV2EventTypes() {
        CaptureStartEvent start = (CaptureStartEvent) JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":1,"type":"CAPTURE_START","startOffsetNanos":0,"endOffsetNanos":0,"durationNanos":0,"label":"run-1","tags":["k6"],"utcAnchor":"2026-12-25T00:00:00Z","javaVersion":"25","screeVersion":"0.1.0","poolName":"hikari","maxPoolSize":10,"sqlFingerprintMode":"NORMALIZED","lockPollIntervalMs":50,"bufferCapacity":16384,"drainTimeoutMillis":5000}
                """);
        assertEquals("run-1", start.label());
        assertEquals(10, start.maxPoolSize());
        assertEquals(50, start.lockPollIntervalMs());

        assertInstanceOf(HttpRequestEvent.class, JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":2,"type":"HTTP_REQUEST","startOffsetNanos":1,"endOffsetNanos":100,"durationNanos":99,"jvmThreadId":7,"requestId":1,"httpMethod":"GET","route":"/orders","httpStatus":200,"outcome":"SUCCESS"}
                """));
        assertInstanceOf(TxBoundaryEvent.class, JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":3,"type":"TX_BOUNDARY","startOffsetNanos":2,"endOffsetNanos":2,"durationNanos":0,"jvmThreadId":7,"requestId":1,"transactionId":5,"managerType":"JPA","phase":"BEFORE_BEGIN"}
                """));
        assertInstanceOf(LeaseAcquireEvent.class, JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":4,"type":"LEASE_ACQUIRE","startOffsetNanos":3,"endOffsetNanos":10,"durationNanos":7,"jvmThreadId":7,"requestId":1,"transactionId":5,"poolName":"hikari","acquireAttemptId":1,"leaseId":2,"outcome":"SUCCESS","mysqlSessionStatus":"AVAILABLE","mysqlConnectionId":42}
                """));
        JdbcExecuteEvent exec = (JdbcExecuteEvent) JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":5,"type":"JDBC_EXECUTE","startOffsetNanos":11,"endOffsetNanos":50,"durationNanos":39,"jvmThreadId":7,"requestId":1,"transactionId":5,"poolName":"hikari","leaseId":2,"jdbcMethod":"executeQuery","sqlFingerprint":"0123456789abcdef","sqlTemplate":"SELECT * FROM t WHERE id = ?","sqlKind":"SELECT","outcome":"SUCCESS"}
                """);
        assertEquals("0123456789abcdef", exec.sqlFingerprint());
        assertEquals("SELECT", exec.sqlKind());
        assertInstanceOf(JdbcCommitEvent.class, JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":6,"type":"JDBC_COMMIT","startOffsetNanos":51,"endOffsetNanos":60,"durationNanos":9,"leaseId":2,"jdbcMethod":"commit","outcome":"SUCCESS"}
                """));
        JdbcRollbackEvent rb = (JdbcRollbackEvent) JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":7,"type":"JDBC_ROLLBACK","startOffsetNanos":61,"endOffsetNanos":65,"durationNanos":4,"leaseId":2,"jdbcMethod":"rollback","rollbackScope":"SAVEPOINT","outcome":"SUCCESS"}
                """);
        assertEquals("SAVEPOINT", rb.rollbackScope());
        assertInstanceOf(JdbcOtherEvent.class, JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":8,"type":"JDBC_OTHER","startOffsetNanos":66,"endOffsetNanos":68,"durationNanos":2,"leaseId":2,"jdbcMethod":"prepareStatement","outcome":"SUCCESS"}
                """));
        assertInstanceOf(LeaseReleaseEvent.class, JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":9,"type":"LEASE_RELEASE","startOffsetNanos":69,"endOffsetNanos":72,"durationNanos":3,"leaseId":2,"jdbcMethod":"close","outcome":"SUCCESS"}
                """));
        assertInstanceOf(LockPollSampleEvent.class, JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":10,"type":"LOCK_POLL_SAMPLE","startOffsetNanos":20,"endOffsetNanos":22,"durationNanos":2,"pollId":1,"waitRowCount":1,"outcome":"SUCCESS"}
                """));
        LockWaitObservedEvent lock = (LockWaitObservedEvent) JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":11,"type":"LOCK_WAIT_OBSERVED","startOffsetNanos":20,"endOffsetNanos":22,"durationNanos":2,"pollId":1,"waiterConnId":42,"blockerConnId":38,"lockSchema":"shop","lockTable":"inventory","lockType":"RECORD","lockMode":"X"}
                """);
        assertEquals(42L, lock.waiterConnId());
        assertEquals(38L, lock.blockerConnId());
        assertInstanceOf(CaptureEndEvent.class, JsonlEventParser.parseLine(
                """
                {"schemaVersion":2,"captureId":"c1","eventId":12,"type":"CAPTURE_END","startOffsetNanos":100,"endOffsetNanos":105,"durationNanos":5,"status":"COMPLETE","observed":10,"written":10,"dropped":0,"unwritten":0,"openLeases":0,"inFlight":0,"writerFailed":false,"drainTimedOut":false}
                """));
    }

    @Test
    void supportsSchemaV1FallbackDefaults() {
        CaptureStartEvent start = (CaptureStartEvent) JsonlEventParser.parseLine(
                """
                {"schemaVersion":1,"captureId":"legacy","eventId":1,"type":"CAPTURE_START","startOffsetNanos":0,"endOffsetNanos":0,"durationNanos":0,"utcAnchor":"2026-12-11T00:00:00Z"}
                """);
        assertEquals(1, start.schemaVersion());
        assertEquals("capture", start.label());
        assertEquals("OFF", start.sqlFingerprintMode());
        assertTrue(start.tags().isEmpty());

        TxBoundaryEvent tx = (TxBoundaryEvent) JsonlEventParser.parseLine(
                """
                {"schemaVersion":1,"captureId":"legacy","eventId":2,"type":"TX_BOUNDARY","startOffsetNanos":5,"endOffsetNanos":5,"durationNanos":0,"transactionId":9,"phase":"BEFORE_BEGIN"}
                """);
        assertEquals("JDBC", tx.managerType());
    }
}
