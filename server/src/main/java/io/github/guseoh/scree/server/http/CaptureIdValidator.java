package io.github.guseoh.scree.server.http;

import java.util.regex.Pattern;

/** Strict allowlist validator for capture IDs across REST and WebSocket endpoints. */
public final class CaptureIdValidator {
    private static final Pattern SAFE_CAPTURE_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$");

    private CaptureIdValidator() {}

    public static boolean isValid(String captureId) {
        if (captureId == null || captureId.isBlank()) {
            return false;
        }
        if (".".equals(captureId) || "..".equals(captureId) || captureId.contains("..")) {
            return false;
        }
        return SAFE_CAPTURE_ID.matcher(captureId).matches();
    }
}
