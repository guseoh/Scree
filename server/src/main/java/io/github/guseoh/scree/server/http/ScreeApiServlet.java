package io.github.guseoh.scree.server.http;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.PerfettoExporter;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.server.control.LiveCaptureManager;
import io.github.guseoh.scree.server.control.TargetControlClient;
import io.github.guseoh.scree.server.control.TargetControlClient.ProxyResponse;
import io.github.guseoh.scree.server.control.TargetControlClient.TargetStatusResult;
import io.github.guseoh.scree.server.control.TargetControlClient.TargetUnreachableException;
import io.github.guseoh.scree.server.store.CaptureStore;
import io.github.guseoh.scree.server.store.StoreModels.CaptureSummaryView;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/** Local Web Server REST API servlet mapped to /api/* matching docs/design/api-contract.md. */
public final class ScreeApiServlet extends HttpServlet {
    private static final JsonMapper JSON = new JsonMapper();

    private final CaptureStore store;
    private final TargetControlClient targetClient;
    private final LiveCaptureManager captureManager;

    public ScreeApiServlet(CaptureStore store, TargetControlClient targetClient, LiveCaptureManager captureManager) {
        this.store = Objects.requireNonNull(store, "store");
        this.targetClient = Objects.requireNonNull(targetClient, "targetClient");
        this.captureManager = Objects.requireNonNull(captureManager, "captureManager");
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String method = req.getMethod();
        String pathInfo = req.getPathInfo();
        String path = (pathInfo == null || pathInfo.isEmpty()) ? "/" : pathInfo;
        try {
            route(method, path, req, resp);
        } catch (TargetUnreachableException e) {
            writeError(resp, HttpServletResponse.SC_BAD_GATEWAY, "TARGET_APP_UNREACHABLE", e.getMessage());
        } catch (IllegalArgumentException e) {
            writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_QUERY_PARAM", e.getMessage());
        } catch (NoSuchElementException e) {
            writeError(resp, HttpServletResponse.SC_NOT_FOUND, "CAPTURE_NOT_FOUND", e.getMessage());
        } catch (IOException e) {
            writeError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "CAPTURE_PARSE_FAILED", e.getMessage());
        } catch (RuntimeException e) {
            writeError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "STORAGE_ERROR", e.getMessage());
        }
    }

    private void route(String method, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        // Target & control proxy endpoints
        if ("GET".equals(method) && "/target/status".equals(path)) {
            TargetStatusResult status = targetClient.fetchStatus();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("connected", status.connected());
            body.put("controlBaseUrl", status.controlBaseUrl());
            if (status.status() != null) {
                body.put("status", status.status());
            }
            if (status.error() != null) {
                body.put("error", status.error());
            }
            writeJson(resp, HttpServletResponse.SC_OK, body);
            return;
        }
        if ("PUT".equals(method) && "/target/config".equals(path)) {
            String raw = readBody(req);
            JsonNode root;
            try {
                root = JSON.readTree(raw);
            } catch (RuntimeException invalid) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", "Invalid JSON body.");
                return;
            }
            String url = root != null && root.hasNonNull("controlBaseUrl") ? root.get("controlBaseUrl").asString() : "";
            URI updated;
            try {
                updated = targetClient.setControlBaseUrl(url);
            } catch (IllegalArgumentException invalid) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", invalid.getMessage());
                return;
            }
            TargetStatusResult status = targetClient.fetchStatus();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("controlBaseUrl", updated.toString());
            body.put("connected", status.connected());
            if (status.status() != null) {
                body.put("status", status.status());
            }
            if (status.error() != null) {
                body.put("error", status.error());
            }
            writeJson(resp, HttpServletResponse.SC_OK, body);
            return;
        }
        if ("POST".equals(method) && "/captures/start".equals(path)) {
            ProxyResponse proxy = captureManager.startCapture(readBody(req));
            writeRawJson(resp, proxy.statusCode(), proxy.body());
            return;
        }
        if ("POST".equals(method) && "/captures/stop".equals(path)) {
            ProxyResponse proxy = captureManager.stopCapture();
            writeRawJson(resp, proxy.statusCode(), proxy.body());
            return;
        }
        if ("GET".equals(method) && "/captures".equals(path)) {
            String label = req.getParameter("label");
            String tag = req.getParameter("tag");
            List<CaptureSummaryView> captures = store.listCaptures(label, tag);
            writeJson(resp, HttpServletResponse.SC_OK, Map.of("captures", captures));
            return;
        }
        if ("GET".equals(method) && "/compare".equals(path)) {
            String base = req.getParameter("base");
            String target = req.getParameter("target");
            if (base == null || base.isBlank() || target == null || target.isBlank()) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST,
                        "INVALID_QUERY_PARAM", "Both 'base' and 'target' query parameters are required.");
                return;
            }
            writeJson(resp, HttpServletResponse.SC_OK, store.compare(base, target));
            return;
        }

        // Capture-scoped routes: /captures/{captureId}[/...]
        String[] segments = splitPath(path);
        if (segments.length >= 2 && "captures".equals(segments[0])) {
            String captureId = decodeSegment(segments[1]);
            if (!isSafeCaptureId(captureId)) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_QUERY_PARAM", "Invalid captureId.");
                return;
            }
            if (segments.length == 2) {
                if ("PATCH".equals(method)) {
                    handlePatchCapture(captureId, req, resp);
                    return;
                }
                if ("DELETE".equals(method)) {
                    handleDeleteCapture(captureId, resp);
                    return;
                }
            } else if (segments.length == 3) {
                String sub = segments[2];
                if ("POST".equals(method) && "reindex".equals(sub)) {
                    handleReindex(captureId, resp);
                    return;
                }
                if ("GET".equals(method) && "overview".equals(sub)) {
                    var overview = store.findOverview(captureId);
                    if (overview.isEmpty()) {
                        writeCaptureNotFound(resp, captureId);
                        return;
                    }
                    writeJson(resp, HttpServletResponse.SC_OK, ApiResponseMapper.toOverviewPayload(overview.get()));
                    return;
                }
                if ("GET".equals(method) && "timeline".equals(sub)) {
                    handleTimeline(captureId, req, resp);
                    return;
                }
                if ("GET".equals(method) && "locks".equals(sub)) {
                    var locks = store.findLocks(captureId);
                    if (locks.isEmpty()) {
                        writeCaptureNotFound(resp, captureId);
                        return;
                    }
                    writeJson(resp, HttpServletResponse.SC_OK, locks.get());
                    return;
                }
                if ("GET".equals(method) && "sql-hotspots".equals(sub)) {
                    handleSqlHotspots(captureId, req, resp);
                    return;
                }
            } else if (segments.length == 4) {
                if ("GET".equals(method) && "export".equals(segments[2]) && "perfetto".equals(segments[3])) {
                    handlePerfettoExport(captureId, resp);
                    return;
                }
                if ("GET".equals(method) && "leases".equals(segments[2])) {
                    handleLeaseDetail(captureId, segments[3], resp);
                    return;
                }
            }
        }

        writeError(resp, HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND", "Unknown API endpoint: " + method + " " + path);
    }

    private void handlePatchCapture(String captureId, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Optional<CaptureSummaryView> existing = store.findCapture(captureId);
        if (existing.isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        JsonNode root;
        try {
            root = JSON.readTree(readBody(req));
        } catch (RuntimeException invalid) {
            writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", "Invalid JSON body.");
            return;
        }
        String label = null;
        if (root.has("label") && !root.get("label").isNull()) {
            label = root.get("label").asString().trim();
            if (label.isEmpty()) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", "label must not be blank.");
                return;
            }
        }
        List<String> tags = null;
        if (root.has("tags") && !root.get("tags").isNull()) {
            if (!root.get("tags").isArray()) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", "tags must be a JSON array.");
                return;
            }
            tags = new ArrayList<>();
            for (JsonNode n : root.get("tags")) {
                if (n.isString()) {
                    tags.add(n.asString());
                }
            }
        }
        store.updateCaptureMetadata(captureId, label, tags);
        updateMetaJsonIfPresent(existing.get().eventsPath(), label, tags);
        writeJson(resp, HttpServletResponse.SC_OK, store.findCapture(captureId).orElseThrow());
    }

    private void handleDeleteCapture(String captureId, HttpServletResponse resp) throws IOException {
        Optional<CaptureSummaryView> existing = store.findCapture(captureId);
        if (existing.isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        captureManager.stopTracking(captureId);
        store.deleteCapture(captureId);
        deleteCaptureDirectorySafely(existing.get().eventsPath(), captureManager.capturesDir());
        writeJson(resp, HttpServletResponse.SC_OK, Map.of("deleted", true, "captureId", captureId));
    }

    private void handleReindex(String captureId, HttpServletResponse resp) throws IOException {
        Optional<CaptureSummaryView> existing = store.findCapture(captureId);
        Path eventsPath;
        if (existing.isPresent() && existing.get().eventsPath() != null && !existing.get().eventsPath().isBlank()) {
            eventsPath = Path.of(existing.get().eventsPath());
        } else {
            eventsPath = captureManager.capturesDir().resolve(captureId).resolve("events.jsonl");
        }
        if (!Files.isRegularFile(eventsPath)) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        AnalyzedCapture analyzed = store.reindex(captureId, eventsPath);
        writeJson(resp, HttpServletResponse.SC_OK, Map.of(
                "captureId", captureId,
                "status", analyzed.run().status(),
                "completeness", analyzed.run().completeness(),
                "totalLeases", analyzed.leases().size()
        ));
    }

    private void handlePerfettoExport(String captureId, HttpServletResponse resp) throws IOException {
        Optional<CaptureSummaryView> existing = store.findCapture(captureId);
        if (existing.isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        Path eventsPath = Path.of(existing.get().eventsPath());
        if (!Files.isRegularFile(eventsPath)) {
            writeError(resp, HttpServletResponse.SC_NOT_FOUND, "CAPTURE_NOT_FOUND",
                    "Raw events.jsonl not found for capture '" + captureId + "'.");
            return;
        }
        AnalyzedCapture analyzed = CaptureAnalyzer.analyzeFile(eventsPath);
        String json = PerfettoExporter.export(analyzed);
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.setCharacterEncoding(StandardCharsets.UTF_8.name());
        resp.setContentType("application/json");
        resp.setHeader("Content-Disposition", "attachment; filename=\"scree-" + captureId + "-perfetto.json\"");
        resp.getWriter().write(json);
    }

    private void handleTimeline(String captureId, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Long fromNanos = parseOptionalLong(req.getParameter("fromNanos"), "fromNanos");
        Long toNanos = parseOptionalLong(req.getParameter("toNanos"), "toNanos");
        String route = req.getParameter("route");
        boolean onlyContended = Boolean.parseBoolean(req.getParameter("onlyContended"));
        int limit = parseOptionalInt(req.getParameter("limit"), "limit", 2_000);
        if (fromNanos != null && toNanos != null && toNanos < fromNanos) {
            throw new IllegalArgumentException("toNanos must be greater than or equal to fromNanos");
        }
        var view = store.findTimeline(captureId, fromNanos, toNanos, route, onlyContended, limit);
        if (view.isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        writeJson(resp, HttpServletResponse.SC_OK, ApiResponseMapper.toTimelinePayload(view.get()));
    }

    private void handleLeaseDetail(String captureId, String leaseIdSegment, HttpServletResponse resp) throws IOException {
        if (store.findCapture(captureId).isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        long leaseId;
        try {
            leaseId = Long.parseLong(leaseIdSegment);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("leaseId must be a valid integer");
        }
        var detail = store.findLeaseDetail(captureId, leaseId);
        if (detail.isEmpty()) {
            writeError(resp, HttpServletResponse.SC_NOT_FOUND, "LEASE_NOT_FOUND",
                    "Lease '" + leaseId + "' does not exist in capture '" + captureId + "'.");
            return;
        }
        writeJson(resp, HttpServletResponse.SC_OK, ApiResponseMapper.toLeaseDetailPayload(detail.get()));
    }

    private void handleSqlHotspots(String captureId, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Optional<CaptureSummaryView> capture = store.findCapture(captureId);
        if (capture.isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        String sortBy = req.getParameter("sortBy");
        int threshold = parseOptionalInt(req.getParameter("nPlusOneThreshold"), "nPlusOneThreshold", 5);
        var hotspots = store.findSqlHotspots(captureId, sortBy, threshold);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sqlFingerprintMode", capture.get().sqlFingerprintMode());
        body.put("hotspots", hotspots);
        writeJson(resp, HttpServletResponse.SC_OK, body);
    }

    private static void updateMetaJsonIfPresent(String eventsPathRaw, String label, List<String> tags) {
        if (eventsPathRaw == null || eventsPathRaw.isBlank()) {
            return;
        }
        Path eventsPath = Path.of(eventsPathRaw);
        Path parent = eventsPath.getParent();
        if (parent == null) {
            return;
        }
        Path metaPath = parent.resolve("meta.json");
        if (!Files.isRegularFile(metaPath)) {
            return;
        }
        try {
            JsonNode existing = JSON.readTree(Files.readString(metaPath, StandardCharsets.UTF_8));
            Map<String, Object> updated = new LinkedHashMap<>();
            existing.properties().forEach(e -> updated.put(e.getKey(), e.getValue()));
            if (label != null) {
                updated.put("label", label);
            }
            if (tags != null) {
                updated.put("tags", tags);
            }
            Path tmp = parent.resolve("meta.json.tmp");
            Files.writeString(tmp, JSON.writeValueAsString(updated), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, metaPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(tmp, metaPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException ignored) {
            // Keep SQLite metadata authoritative even if meta.json cannot be rewritten.
        }
    }

    private static void deleteCaptureDirectorySafely(String eventsPathRaw, Path capturesRoot) throws IOException {
        if (eventsPathRaw == null || eventsPathRaw.isBlank()) {
            return;
        }
        Path parent = Path.of(eventsPathRaw).toAbsolutePath().normalize().getParent();
        Path root = capturesRoot.toAbsolutePath().normalize();
        if (parent == null || !Files.exists(parent)) {
            return;
        }
        if (!parent.startsWith(root) || parent.equals(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(parent)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static String[] splitPath(String path) {
        String trimmed = path.startsWith("/") ? path.substring(1) : path;
        if (trimmed.isEmpty()) {
            return new String[0];
        }
        return trimmed.split("/");
    }

    private static String decodeSegment(String raw) {
        return URLDecoder.decode(raw, StandardCharsets.UTF_8);
    }

    private static boolean isSafeCaptureId(String id) {
        return id != null && !id.isBlank()
                && !id.contains("..") && !id.contains("/") && !id.contains("\\") && id.indexOf('\0') < 0;
    }

    private static Long parseOptionalLong(String raw, String name) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a valid integer");
        }
    }

    private static int parseOptionalInt(String raw, String name, int defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a valid integer");
        }
    }

    private static String readBody(HttpServletRequest req) throws IOException {
        return new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    private void writeCaptureNotFound(HttpServletResponse resp, String captureId) throws IOException {
        writeError(resp, HttpServletResponse.SC_NOT_FOUND, "CAPTURE_NOT_FOUND",
                "Capture '" + captureId + "' does not exist in local capture store.");
    }

    private static void writeError(HttpServletResponse resp, int status, String code, String message) throws IOException {
        writeJson(resp, status, ApiResponseMapper.toErrorPayload(code, message, Map.of()));
    }

    private static void writeJson(HttpServletResponse resp, int status, Object body) throws IOException {
        writeRawJson(resp, status, JSON.writeValueAsString(body));
    }

    private static void writeRawJson(HttpServletResponse resp, int status, String json) throws IOException {
        resp.setStatus(status);
        resp.setCharacterEncoding(StandardCharsets.UTF_8.name());
        resp.setContentType("application/json");
        resp.getWriter().write(json == null ? "{}" : json);
    }
}
