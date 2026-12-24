package io.github.guseoh.scree.core.event;

/** Safe, non-sensitive error metadata allowed in capture artifacts. */
public record SafeError(String exceptionClass, String sqlState, Integer vendorCode) {}
