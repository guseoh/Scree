package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.analyzer.model.AnalyzedCapture.JdbcOperationRecord;
import io.github.guseoh.scree.core.event.JdbcCommitEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.JdbcOtherEvent;
import io.github.guseoh.scree.core.event.JdbcRollbackEvent;
import io.github.guseoh.scree.core.event.LeaseReleaseEvent;
import io.github.guseoh.scree.core.event.SafeError;
import io.github.guseoh.scree.core.event.ScreeEvent;

/** Shared converter from raw ScreeEvent JDBC records to analyzed JdbcOperationRecord. */
public final class JdbcOperationMapper {
    private JdbcOperationMapper() {}

    public static JdbcOperationRecord fromEvent(ScreeEvent event) {
        return switch (event) {
            case JdbcExecuteEvent ex -> build(ex.eventId(), ex.leaseId(), ex.requestId(), ex.transactionId(),
                    ex.sqlFingerprint(), ex.sqlTemplate(), ex.sqlKind(), "JDBC_EXECUTE", ex.jdbcMethod(),
                    null, ex.outcome(), ex.error(), ex.startOffsetNanos(), ex.endOffsetNanos(), ex.durationNanos());
            case JdbcCommitEvent c -> build(c.eventId(), c.leaseId(), c.requestId(), c.transactionId(),
                    null, null, null, "JDBC_COMMIT", c.jdbcMethod(),
                    null, c.outcome(), c.error(), c.startOffsetNanos(), c.endOffsetNanos(), c.durationNanos());
            case JdbcRollbackEvent r -> build(r.eventId(), r.leaseId(), r.requestId(), r.transactionId(),
                    null, null, null, "JDBC_ROLLBACK", r.jdbcMethod(),
                    r.rollbackScope(), r.outcome(), r.error(), r.startOffsetNanos(), r.endOffsetNanos(), r.durationNanos());
            case JdbcOtherEvent o -> build(o.eventId(), o.leaseId(), o.requestId(), o.transactionId(),
                    null, null, null, "JDBC_OTHER", o.jdbcMethod(),
                    null, o.outcome(), o.error(), o.startOffsetNanos(), o.endOffsetNanos(), o.durationNanos());
            case LeaseReleaseEvent rel -> build(rel.eventId(), rel.leaseId(), rel.requestId(), rel.transactionId(),
                    null, null, null, "LEASE_RELEASE", rel.jdbcMethod(),
                    null, rel.outcome(), rel.error(), rel.startOffsetNanos(), rel.endOffsetNanos(), rel.durationNanos());
            default -> null;
        };
    }

    private static JdbcOperationRecord build(long eventId, long leaseId, Long requestId, Long transactionId,
                                             String sqlFingerprint, String sqlTemplate, String sqlKind,
                                             String category, String jdbcMethod, String rollbackScope,
                                             String outcome, SafeError error,
                                             long start, long end, long duration) {
        return new JdbcOperationRecord(
                eventId, leaseId, requestId, transactionId,
                sqlFingerprint, sqlTemplate, sqlKind, category, jdbcMethod, rollbackScope, outcome,
                error == null ? null : error.exceptionClass(),
                error == null ? null : error.sqlState(),
                error == null ? null : error.vendorCode(),
                start, end, duration);
    }
}
