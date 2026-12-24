package io.github.guseoh.scree.core.event;

/** Controls how much normalized SQL metadata is retained in capture events. */
public enum SqlFingerprintMode {
    NORMALIZED,
    HASH_ONLY,
    OFF
}
