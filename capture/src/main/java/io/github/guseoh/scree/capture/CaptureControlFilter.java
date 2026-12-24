package io.github.guseoh.scree.capture;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Loopback-only HTTP control endpoint for starting, stopping, and inspecting dynamic captures.
 * Disabled unless explicitly enabled; blocked in production profiles unless overridden.
 */
public final class CaptureControlFilter extends OncePerRequestFilter {
    public static final String DEFAULT_BASE_PATH = "/internal/scree";

    private final CaptureController controller;
    private final String basePath;
    private final boolean enabled;
    private final boolean prodProfileActive;
    private final boolean allowInProd;
    private final JsonMapper mapper = JsonMapper.builder()
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    public CaptureControlFilter(CaptureController controller, String basePath, boolean enabled,
                                boolean prodProfileActive, boolean allowInProd) {
        this.controller = Objects.requireNonNull(controller, "controller");
        String normalized = (basePath == null || basePath.isBlank()) ? DEFAULT_BASE_PATH : basePath.trim();
        this.basePath = normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
        this.enabled = enabled;
        this.prodProfileActive = prodProfileActive;
        this.allowInProd = allowInProd;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!enabled || !matchesBasePath(path)) {
            chain.doFilter(request, response);
            return;
        }
        if (prodProfileActive && !allowInProd) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN,
                    "CONTROL_DISABLED_IN_PROD", "Scree control endpoint is disabled when a production profile is active.");
            return;
        }
        if (!isLoopback(request.getRemoteAddr())) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN,
                    "LOCALHOST_ONLY", "Scree control endpoint accepts loopback requests only.");
            return;
        }
        String subPath = path.substring(basePath.length());
        String method = request.getMethod();
        if ("GET".equals(method) && "/status".equals(subPath)) {
            writeJson(response, HttpServletResponse.SC_OK, controller.status());
            return;
        }
        if ("POST".equals(method) && "/captures/start".equals(subPath)) {
            handleStart(request, response);
            return;
        }
        if ("POST".equals(method) && "/captures/stop".equals(subPath)) {
            handleStop(response);
            return;
        }
        writeError(response, HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND", "Unknown Scree control endpoint.");
    }

    private void handleStart(HttpServletRequest request, HttpServletResponse response) throws IOException {
        CaptureController.StartRequest startRequest;
        try {
            startRequest = parseStartRequest(request);
        } catch (RuntimeException invalid) {
            writeError(response, HttpServletResponse.SC_BAD_REQUEST,
                    "INVALID_CAPTURE_CONFIG", "Invalid capture start request.");
            return;
        }
        try {
            CaptureController.StartResult result = controller.start(startRequest);
            writeJson(response, HttpServletResponse.SC_ACCEPTED, result);
        } catch (CaptureController.CaptureAlreadyRunningException conflict) {
            writeError(response, HttpServletResponse.SC_CONFLICT,
                    "CAPTURE_ALREADY_RUNNING", conflict.getMessage());
        }
    }

    private void handleStop(HttpServletResponse response) throws IOException {
        try {
            CaptureController.StopResult raw = controller.stop();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("captureId", raw.captureId());
            body.put("state", raw.state());
            body.put("completeness", raw.completeness());
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("observedEvents", raw.summary().observed());
            summary.put("writtenEvents", raw.summary().written());
            summary.put("droppedEvents", raw.summary().dropped());
            summary.put("unwrittenEvents", raw.summary().unwritten());
            summary.put("openLeases", raw.summary().openLeases());
            summary.put("writerFailed", raw.summary().writerFailed());
            summary.put("drainTimedOut", raw.summary().drainTimedOut());
            body.put("summary", summary);
            writeJson(response, HttpServletResponse.SC_OK, body);
        } catch (CaptureController.NoActiveCaptureException conflict) {
            writeError(response, HttpServletResponse.SC_CONFLICT,
                    "NO_ACTIVE_CAPTURE", conflict.getMessage());
        }
    }

    private CaptureController.StartRequest parseStartRequest(HttpServletRequest request) throws IOException {
        String body = new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (body.isBlank()) {
            return new CaptureController.StartRequest("capture", List.of(), null, null,
                    SqlFingerprintMode.NORMALIZED, null);
        }
        JsonNode root = mapper.readTree(body);
        String label = root.hasNonNull("label") ? root.get("label").asString() : "capture";
        List<String> tags = new ArrayList<>();
        if (root.has("tags") && root.get("tags").isArray()) {
            for (JsonNode tag : root.get("tags")) {
                if (tag.isString()) {
                    tags.add(tag.asString());
                }
            }
        }
        Integer durationSeconds = root.hasNonNull("durationSeconds") ? root.get("durationSeconds").asInt() : null;
        if (durationSeconds != null && durationSeconds <= 0) {
            throw new IllegalArgumentException("durationSeconds must be positive");
        }
        Integer bufferCapacity = root.hasNonNull("bufferCapacity") ? root.get("bufferCapacity").asInt() : null;
        if (bufferCapacity != null && bufferCapacity <= 0) {
            throw new IllegalArgumentException("bufferCapacity must be positive");
        }
        SqlFingerprintMode mode = root.hasNonNull("sqlFingerprintMode")
                ? SqlFingerprintMode.valueOf(root.get("sqlFingerprintMode").asString())
                : SqlFingerprintMode.NORMALIZED;
        CaptureController.LockPollingConfig lockPolling = null;
        if (root.hasNonNull("lockPolling") && root.get("lockPolling").isObject()) {
            JsonNode lp = root.get("lockPolling");
            boolean lpEnabled = lp.has("enabled") && lp.get("enabled").asBoolean();
            Integer intervalMs = lp.hasNonNull("intervalMs") ? lp.get("intervalMs").asInt() : null;
            lockPolling = new CaptureController.LockPollingConfig(lpEnabled, intervalMs);
        }
        return new CaptureController.StartRequest(label, tags, durationSeconds, bufferCapacity, mode, lockPolling);
    }

    private boolean matchesBasePath(String path) {
        return path != null && (path.equals(basePath) || path.startsWith(basePath + "/"));
    }

    static boolean isLoopback(String remoteAddr) {
        if (remoteAddr == null || remoteAddr.isBlank()) {
            return false;
        }
        if ("127.0.0.1".equals(remoteAddr) || "::1".equals(remoteAddr) || "0:0:0:0:0:0:0:1".equals(remoteAddr)) {
            return true;
        }
        try {
            return InetAddress.getByName(remoteAddr).isLoopbackAddress();
        } catch (UnknownHostException ignored) {
            return false;
        }
    }

    private void writeError(HttpServletResponse response, int status, String code, String message) throws IOException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("errorCode", code);
        payload.put("message", message);
        payload.put("details", Map.of());
        writeJson(response, status, payload);
    }

    private void writeJson(HttpServletResponse response, int status, Object body) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        response.getWriter().write(mapper.writeValueAsString(body));
    }
}
