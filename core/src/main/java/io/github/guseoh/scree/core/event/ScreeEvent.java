package io.github.guseoh.scree.core.event;

/** Sealed hierarchy representing the versioned JSONL event schema v2. */
public sealed interface ScreeEvent permits
        CaptureStartEvent,
        HttpRequestEvent,
        TxBoundaryEvent,
        LeaseAcquireEvent,
        JdbcExecuteEvent,
        JdbcCommitEvent,
        JdbcRollbackEvent,
        JdbcOtherEvent,
        LeaseReleaseEvent,
        ExternalIoEvent,
        LockPollSampleEvent,
        LockWaitObservedEvent,
        CaptureEndEvent {

    int SCHEMA_VERSION = 2;

    int schemaVersion();

    String captureId();

    long eventId();

    String type();

    long startOffsetNanos();

    long endOffsetNanos();

    long durationNanos();
}
