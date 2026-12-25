package io.github.guseoh.scree.analyzer.model;

/** Exclusive attribution buckets whose durations sum to a complete lease duration. */
public enum AttributionCategory {
    JDBC_EXECUTE,
    JDBC_COMMIT_ROLLBACK,
    JDBC_OTHER,
    EXTERNAL_IO_OBSERVED,
    NON_JDBC_RESIDUAL,
    UNKNOWN
}
