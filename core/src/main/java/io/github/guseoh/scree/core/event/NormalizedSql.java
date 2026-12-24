package io.github.guseoh.scree.core.event;

/** Normalized SQL identity without raw literal or binding values. */
public record NormalizedSql(String fingerprint, String template, SqlKind kind) {}
