package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Loopback-only HTTP control endpoint for starting, stopping, and inspecting dynamic captures.
 * Disabled unless explicitly enabled; blocked in production profiles unless overridden.
 */
public final class CaptureControlFilter extends OncePerRequestFilter {
    public static final String DEFAULT_BASE_PATH = "/internal/scree";
    static final int MAX_REQUEST_BODY_BYTES = 16 * 1024;
    static final int MAX_BUFFER_CAPACITY = 1_048_576;
    static final int MAX_DURATION_SECONDS = 86_400;
    static final int MAX_LABEL_LENGTH = 200;
    static final int MAX_TAGS_COUNT = 32;
    static final int MAX_TAG_LENGTH = 64;

    private final CaptureController controller;
    private final String basePath;
    private final boolean enabled;
    private final boolean prodProfileActive;
    private final boolean allowInProd;

    public CaptureControlFilter(CaptureController controller, String basePath, boolean enabled,
                                boolean prodProfileActive, boolean allowInProd) {
        this.controller = Objects.requireNonNull(controller, "controller");
        this.basePath = normalizeBasePath(basePath);
        this.enabled = enabled;
        this.prodProfileActive = prodProfileActive;
        this.allowInProd = allowInProd;
    }

    static String normalizeBasePath(String rawBasePath) {
        String normalized = (rawBasePath == null || rawBasePath.isBlank()) ? DEFAULT_BASE_PATH : rawBasePath.trim();
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if ("/".equals(normalized) || !normalized.startsWith("/")) {
            throw new IllegalArgumentException("basePath must start with '/' and must not be root '/'");
        }
        return normalized;
    }

    static String stripContextPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return "";
        }
        String ctx = request.getContextPath();
        if (ctx != null && !ctx.isEmpty() && uri.startsWith(ctx)) {
            return uri.substring(ctx.length());
        }
        return uri;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path;
        try {
            path = enabled ? stripContextPath(request) : null;
        } catch (RuntimeException failure) {
            path = null; // not a control request; never fail the application's own request
        }
        if (!matchesBasePath(path)) {
            chain.doFilter(request, response);
            return;
        }
        if (prodProfileActive && !allowInProd) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN,
                    "CONTROL_DISABLED_IN_PROD", "Scree control endpoint is disabled when a production profile is active.");
            return;
        }
        if (hasProxyHeaders(request) || !isLoopback(request.getRemoteAddr())) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN,
                    "LOCALHOST_ONLY", "Scree control endpoint accepts direct loopback requests only.");
            return;
        }
        if (!isAllowedBrowserOrigin(request)) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN,
                    "FORBIDDEN_ORIGIN", "Cross-origin requests to Scree control endpoint are rejected.");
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
        } catch (BodyTooLargeException tooLarge) {
            writeError(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE,
                    "INVALID_CAPTURE_CONFIG", tooLarge.getMessage());
            return;
        } catch (RuntimeException invalid) {
            writeError(response, HttpServletResponse.SC_BAD_REQUEST,
                    "INVALID_CAPTURE_CONFIG", "Invalid capture start request: " + invalid.getMessage());
            return;
        }
        try {
            CaptureController.StartResult result = controller.start(startRequest);
            writeJson(response, HttpServletResponse.SC_ACCEPTED, result);
        } catch (CaptureController.CaptureAlreadyRunningException conflict) {
            writeError(response, HttpServletResponse.SC_CONFLICT,
                    "CAPTURE_ALREADY_RUNNING", conflict.getMessage());
        } catch (IllegalArgumentException invalid) {
            writeError(response, HttpServletResponse.SC_BAD_REQUEST,
                    "INVALID_CAPTURE_CONFIG", invalid.getMessage());
        } catch (IOException ioFailure) {
            writeError(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "CAPTURE_START_FAILED", "Failed to start capture session.");
        }
    }

    private void handleStop(HttpServletResponse response) throws IOException {
        try {
            CaptureController.StopResult raw = controller.stop();
            StopResponse body = new StopResponse(
                    raw.captureId(),
                    raw.state(),
                    raw.completeness(),
                    raw.summary().toDto()
            );
            writeJson(response, HttpServletResponse.SC_OK, body);
        } catch (CaptureController.NoActiveCaptureException conflict) {
            writeError(response, HttpServletResponse.SC_CONFLICT,
                    "NO_ACTIVE_CAPTURE", conflict.getMessage());
        }
    }

    private CaptureController.StartRequest parseStartRequest(HttpServletRequest request) throws IOException {
        String body = readBoundedBody(request.getInputStream(), MAX_REQUEST_BODY_BYTES);
        if (body.isBlank()) {
            return new CaptureController.StartRequest("capture", List.of(), null, null,
                    SqlFingerprintMode.NORMALIZED, null);
        }
        JsonNode root = ScreeEventJson.MAPPER.readTree(body);
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("request body must be a JSON object");
        }
        String label = "capture";
        if (root.has("label") && !root.get("label").isNull()) {
            if (!root.get("label").isString()) {
                throw new IllegalArgumentException("label must be a string");
            }
            label = root.get("label").asString().trim();
            if (label.isEmpty() || label.length() > MAX_LABEL_LENGTH) {
                throw new IllegalArgumentException("label length must be between 1 and " + MAX_LABEL_LENGTH);
            }
        }
        List<String> tags = new ArrayList<>();
        if (root.has("tags") && !root.get("tags").isNull()) {
            JsonNode tagsNode = root.get("tags");
            if (!tagsNode.isArray()) {
                throw new IllegalArgumentException("tags must be an array of strings");
            }
            if (tagsNode.size() > MAX_TAGS_COUNT) {
                throw new IllegalArgumentException("tags must contain at most " + MAX_TAGS_COUNT + " items");
            }
            for (JsonNode tag : tagsNode) {
                if (!tag.isString()) {
                    throw new IllegalArgumentException("each tag must be a string");
                }
                String value = tag.asString();
                if (value.length() > MAX_TAG_LENGTH) {
                    throw new IllegalArgumentException("tag length must not exceed " + MAX_TAG_LENGTH);
                }
                tags.add(value);
            }
        }
        Integer durationSeconds = readPositiveBoundedInt(root, "durationSeconds", MAX_DURATION_SECONDS);
        Integer bufferCapacity = readPositiveBoundedInt(root, "bufferCapacity", MAX_BUFFER_CAPACITY);
        SqlFingerprintMode mode = SqlFingerprintMode.NORMALIZED;
        if (root.has("sqlFingerprintMode") && !root.get("sqlFingerprintMode").isNull()) {
            if (!root.get("sqlFingerprintMode").isString()) {
                throw new IllegalArgumentException("sqlFingerprintMode must be a string");
            }
            mode = SqlFingerprintMode.valueOf(root.get("sqlFingerprintMode").asString());
        }
        CaptureController.LockPollingConfig lockPolling = null;
        if (root.has("lockPolling") && !root.get("lockPolling").isNull()) {
            JsonNode lp = root.get("lockPolling");
            if (!lp.isObject()) {
                throw new IllegalArgumentException("lockPolling must be a JSON object");
            }
            boolean lpEnabled = lp.has("enabled") && lp.get("enabled").isBoolean() && lp.get("enabled").asBoolean();
            Integer intervalMs = readPositiveBoundedInt(lp, "intervalMs", MySqlLockPoller.MAX_INTERVAL_MS * 10);
            lockPolling = new CaptureController.LockPollingConfig(lpEnabled, intervalMs);
        }
        return new CaptureController.StartRequest(label, tags, durationSeconds, bufferCapacity, mode, lockPolling);
    }

    private static Integer readPositiveBoundedInt(JsonNode obj, String field, int max) {
        if (!obj.has(field) || obj.get(field).isNull()) {
            return null;
        }
        JsonNode node = obj.get(field);
        if (!node.isIntegralNumber()) {
            throw new IllegalArgumentException(field + " must be an integer");
        }
        int val = node.asInt();
        if (val <= 0 || val > max) {
            throw new IllegalArgumentException(field + " must be between 1 and " + max);
        }
        return val;
    }

    private static String readBoundedBody(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            total += n;
            if (total > maxBytes) {
                throw new BodyTooLargeException("Request body exceeds " + maxBytes + " bytes.");
            }
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static boolean hasProxyHeaders(HttpServletRequest request) {
        return request.getHeader("Forwarded") != null || request.getHeader("X-Forwarded-For") != null;
    }

    /** Rejects cross-origin browser requests (CSRF) while allowing non-browser loopback clients without Origin. */
    static boolean isAllowedBrowserOrigin(HttpServletRequest request) {
        String secFetchSite = request.getHeader("Sec-Fetch-Site");
        if (secFetchSite != null && "cross-site".equalsIgnoreCase(secFetchSite.trim())) {
            return false;
        }
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            return true;
        }
        try {
            URI uri = URI.create(origin.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            if (uri.getUserInfo() != null) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;
            }
            String clean = host.startsWith("[") && host.endsWith("]")
                    ? host.substring(1, host.length() - 1)
                    : host;
            return "localhost".equalsIgnoreCase(clean) || isLoopback(clean);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private boolean matchesBasePath(String path) {
        return path != null && (path.equals(basePath) || path.startsWith(basePath + "/"));
    }

    /** Matches literal loopback IPv4/IPv6 addresses without triggering blocking DNS lookups. */
    static boolean isLoopback(String remoteAddr) {
        if (remoteAddr == null || remoteAddr.isBlank()) {
            return false;
        }
        String addr = remoteAddr.trim();
        if ("::1".equals(addr) || "0:0:0:0:0:0:0:1".equals(addr) || "127.0.0.1".equals(addr)) {
            return true;
        }
        if (addr.startsWith("127.")) {
            String[] parts = addr.split("\\.");
            if (parts.length == 4) {
                for (String p : parts) {
                    try {
                        int octet = Integer.parseInt(p);
                        if (octet < 0 || octet > 255) {
                            return false;
                        }
                    } catch (NumberFormatException ignored) {
                        return false;
                    }
                }
                return true;
            }
        }
        return false;
    }

    private void writeError(HttpServletResponse response, int status, String code, String message) throws IOException {
        writeJson(response, status, new ErrorResponse(code, message, Map.of()));
    }

    private void writeJson(HttpServletResponse response, int status, Object body) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        response.getWriter().write(ScreeEventJson.toJson(body));
    }

    private record StopResponse(
            String captureId,
            String state,
            String completeness,
            CaptureSession.SummaryDto summary
    ) {}

    private record ErrorResponse(
            String errorCode,
            String message,
            Map<String, Object> details
    ) {}

    private static final class BodyTooLargeException extends RuntimeException {
        BodyTooLargeException(String message) {
            super(message);
        }
    }
}
