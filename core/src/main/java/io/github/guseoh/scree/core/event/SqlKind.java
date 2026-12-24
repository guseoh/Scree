package io.github.guseoh.scree.core.event;

/** Coarse SQL statement classification derived after comment and literal stripping. */
public enum SqlKind {
    SELECT,
    INSERT,
    UPDATE,
    DELETE,
    DDL,
    OTHER
}
