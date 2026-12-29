package io.github.guseoh.scree.server.http;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.JsonlEventParser;
import io.github.guseoh.scree.analyzer.MarkdownReportExporter;
import io.github.guseoh.scree.analyzer.MarkdownReportExporter.SqlSummaryRow;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.server.control.DemoCaptureSeeder;
import io.github.guseoh.scree.server.control.LiveCaptureManager;
import io.github.guseoh.scree.server.control.TargetControlClient;
import io.github.guseoh.scree.server.control.TargetControlClient.ProxyResponse;
import io.github.guseoh.scree.server.control.TargetControlClient.TargetStatusResult;
import io.github.guseoh.scree.server.control.TargetControlClient.TargetUnreachableException;
import io.github.guseoh.scree.server.http.ApiResponses.CapturesListResponse;
import io.github.guseoh.scree.server.http.ApiResponses.DeleteCaptureResponse;
import io.github.guseoh.scree.server.http.ApiResponses.DemoSeedResponse;
import io.github.guseoh.scree.server.http.ApiResponses.ErrorResponse;
import io.github.guseoh.scree.server.http.ApiResponses.LeaseDetailResponse;
import io.github.guseoh.scree.server.http.ApiResponses.OverviewResponse;
import io.github.guseoh.scree.server.http.ApiResponses.ReindexResponse;
import io.github.guseoh.scree.server.http.ApiResponses.SqlHotspotsResponse;
import io.github.guseoh.scree.server.http.ApiResponses.TargetStatusResponse;
import io.github.guseoh.scree.server.http.ApiResponses.TimelineResponse;
import io.github.guseoh.scree.server.store.CaptureStore;
import io.github.guseoh.scree.server.store.StoreModels.CaptureSummaryView;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Local Web Server REST API servlet mapped to /api/* using typed immutable record DTOs. */
public final class ScreeApiServlet extends HttpServlet {
    static final int MAX_REQUEST_BODY_BYTES = 1024 * 1024;
    static final int MAX_IMPORT_BODY_BYTES = 32 * 1024 * 1024;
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
        if (LoopbackOriginValidator.isCrossSiteFetch(req.getHeader("Sec-Fetch-Site"))
                || !LoopbackOriginValidator.isAllowedOrigin(req.getHeader("Origin"))) {
            writeError(resp, HttpServletResponse.SC_FORBIDDEN,
                    "FORBIDDEN_ORIGIN", "Cross-origin requests to Scree API are rejected.");
            return;
        }
        String method = req.getMethod();
        String pathInfo = req.getPathInfo();
        String path = (pathInfo == null || pathInfo.isEmpty()) ? "/" : pathInfo;
        try {
            route(method, path, req, resp);
        } catch (BodyTooLargeException e) {
            writeError(resp, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "PAYLOAD_TOO_LARGE", e.getMessage());
        } catch (TargetUnreachableException e) {
            writeError(resp, HttpServletResponse.SC_BAD_GATEWAY, "TARGET_APP_UNREACHABLE", e.getMessage());
        } catch (IllegalArgumentException e) {
            writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_QUERY_PARAM", e.getMessage());
        } catch (NoSuchElementException e) {
            writeError(resp, HttpServletResponse.SC_NOT_FOUND, "CAPTURE_NOT_FOUND", e.getMessage());
        } catch (IOException e) {
            System.err.println("[scree-api] I/O error on " + method + " " + path + ": " + e.getMessage());
            writeError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "CAPTURE_PARSE_FAILED", "Internal I/O error.");
        } catch (RuntimeException e) {
            System.err.println("[scree-api] Unexpected error on " + method + " " + path + ": " + e);
            e.printStackTrace(System.err);
            writeError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "STORAGE_ERROR", "Internal server error.");
        }
    }

    private void route(String method, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if ("GET".equals(method) && "/target/status".equals(path)) {
            TargetStatusResult status = targetClient.fetchStatus();
            writeJson(resp, HttpServletResponse.SC_OK, new TargetStatusResponse(
                    status.connected(), status.controlBaseUrl(), status.status(), status.error()));
            return;
        }
        if ("PUT".equals(method) && "/target/config".equals(path)) {
            String raw = readBoundedBody(req);
            JsonNode root;
            try {
                root = JSON.readTree(raw);
            } catch (RuntimeException invalid) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", "Invalid JSON body.");
                return;
            }
            if (root == null || !root.isObject()) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", "Body must be a JSON object.");
                return;
            }
            String url = root.hasNonNull("controlBaseUrl") ? root.get("controlBaseUrl").asString() : "";
            URI updated;
            try {
                updated = targetClient.setControlBaseUrl(url);
            } catch (IllegalArgumentException invalid) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", invalid.getMessage());
                return;
            }
            TargetStatusResult status = targetClient.fetchStatus();
            writeJson(resp, HttpServletResponse.SC_OK, new TargetStatusResponse(
                    status.connected(), updated.toString(), status.status(), status.error()));
            return;
        }
        if ("POST".equals(method) && "/captures/start".equals(path)) {
            ProxyResponse proxy = captureManager.startCapture(readBoundedBody(req));
            writeRawJson(resp, proxy.statusCode(), proxy.body());
            return;
        }
        if ("POST".equals(method) && "/captures/stop".equals(path)) {
            ProxyResponse proxy = captureManager.stopCapture();
            writeRawJson(resp, proxy.statusCode(), proxy.body());
            return;
        }
        if ("POST".equals(method) && "/captures/import".equals(path)) {
            handleImportJsonl(req, resp);
            return;
        }
        if ("GET".equals(method) && "/captures".equals(path)) {
            String label = req.getParameter("label");
            String tag = req.getParameter("tag");
            List<CaptureSummaryView> captures = store.listCaptures(label, tag);
            writeJson(resp, HttpServletResponse.SC_OK, new CapturesListResponse(captures));
            return;
        }
        if ("POST".equals(method) && "/demo/seed".equals(path)) {
            List<CaptureSummaryView> seeded = DemoCaptureSeeder.seed(captureManager.capturesDir(), store);
            writeJson(resp, HttpServletResponse.SC_OK, new DemoSeedResponse(seeded));
            return;
        }
        if ("GET".equals(method) && "/compare/export/markdown".equals(path)) {
            handleCompareMarkdownExport(req, resp);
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
            if (!CaptureIdValidator.isValid(base) || !CaptureIdValidator.isValid(target)) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST,
                        "INVALID_QUERY_PARAM", "Invalid captureId in compare parameters.");
                return;
            }
            writeJson(resp, HttpServletResponse.SC_OK, store.compare(base, target));
            return;
        }

        String[] segments = splitPath(path);
        if (segments.length >= 2 && "captures".equals(segments[0])) {
            // HttpServletRequest.getPathInfo() is already URL-decoded by Tomcat; do not double-decode.
            String captureId = segments[1];
            if (!CaptureIdValidator.isValid(captureId)) {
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
                if ("GET".equals(method) && "pool-waits".equals(sub)) {
                    writeJson(resp, HttpServletResponse.SC_OK, store.poolWaits(captureId));
                    return;
                }
                if ("GET".equals(method) && "overview".equals(sub)) {
                    var overview = store.findOverview(captureId);
                    if (overview.isEmpty()) {
                        writeCaptureNotFound(resp, captureId);
                        return;
                    }
                    writeJson(resp, HttpServletResponse.SC_OK, OverviewResponse.from(overview.get()));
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
                if ("GET".equals(method) && "export".equals(segments[2]) && "markdown".equals(segments[3])) {
                    handleMarkdownExport(captureId, resp);
                    return;
                }
                if ("GET".equals(method) && "requests".equals(segments[2])) {
                    try {
                        long id = Long.parseLong(segments[3]);
                        writeJson(resp, HttpServletResponse.SC_OK, store.requestFlow(captureId, id));
                    } catch (NumberFormatException badId) {
                        writeError(resp, 400, "INVALID_REQUEST_ID", "Invalid request ID");
                    }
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
            root = JSON.readTree(readBoundedBody(req));
        } catch (RuntimeException invalid) {
            writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", "Invalid JSON body.");
            return;
        }
        if (root == null || !root.isObject()) {
            writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", "Body must be a JSON object.");
            return;
        }
        String label = null;
        if (root.has("label") && !root.get("label").isNull()) {
            if (!root.get("label").isString()) {
                writeError(resp, HttpServletResponse.SC_BAD_REQUEST, "INVALID_CAPTURE_CONFIG", "label must be a string.");
                return;
            }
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
        captureManager.updateMetaJsonIfPresent(existing.get().eventsPath(), label, tags);
        writeJson(resp, HttpServletResponse.SC_OK, store.findCapture(captureId).orElseThrow());
    }

    private void handleDeleteCapture(String captureId, HttpServletResponse resp) throws IOException {
        Optional<CaptureSummaryView> existing = store.findCapture(captureId);
        if (existing.isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        captureManager.stopTracking(captureId);
        // Delete on-disk directory first so a Windows file-lock failure doesn't orphan/resurrect the capture.
        captureManager.deleteCaptureDirectorySafely(existing.get().eventsPath());
        store.deleteCapture(captureId);
        writeJson(resp, HttpServletResponse.SC_OK, new DeleteCaptureResponse(true, captureId));
    }

    private void handleReindex(String captureId, HttpServletResponse resp) throws IOException {
        Path eventsPath = resolveEventsPath(captureId, store.findCapture(captureId));
        if (!Files.isRegularFile(eventsPath)) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        AnalyzedCapture analyzed = store.reindex(captureId, eventsPath);
        writeJson(resp, HttpServletResponse.SC_OK, new ReindexResponse(
                captureId, analyzed.run().status(), analyzed.run().completeness(), analyzed.leases().size()));
    }

    private void handlePerfettoExport(String captureId, HttpServletResponse resp) throws IOException {
        Optional<String> exported = store.exportPerfetto(captureId);
        if (exported.isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.setCharacterEncoding(StandardCharsets.UTF_8.name());
        resp.setContentType("application/json");
        resp.setHeader("Content-Disposition", "attachment; filename=\"scree-" + captureId + "-perfetto.json\"");
        resp.getWriter().write(exported.get());
    }

    private void handleMarkdownExport(String captureId, HttpServletResponse resp) throws IOException {
        var overview = store.findOverview(captureId);
        if (overview.isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        var sqlHotspots = store.findSqlHotspots(captureId, "totalTime", CaptureAnalyzer.DEFAULT_N_PLUS_ONE_THRESHOLD);
        var locks = store.findLocks(captureId).orElse(null);
        List<SqlSummaryRow> sqlRows = sqlHotspots.stream()
                .map(h -> new SqlSummaryRow(
                        h.sqlKind(),
                        h.sqlTemplate() != null ? h.sqlTemplate() : h.sqlFingerprint(),
                        h.executionCount(), h.totalDurationMs(), h.p95DurationMs(),
                        h.maxPerLeaseRepeat(), h.nPlusOneSuspectedLeases(),
                        h.sqlFingerprint(), h.maxPerRequestRepeat(), h.nPlusOneSuspectedRequests()))
                .toList();
        String md = MarkdownReportExporter.exportCapture(overview.get(), sqlRows, locks);
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.setCharacterEncoding(StandardCharsets.UTF_8.name());
        resp.setContentType("text/markdown; charset=utf-8");
        resp.setHeader("Content-Disposition", "attachment; filename=\"scree-" + captureId + "-report.md\"");
        resp.getWriter().write(md);
    }

    private void handleCompareMarkdownExport(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String base = req.getParameter("base");
        String target = req.getParameter("target");
        if (base == null || base.isBlank() || target == null || target.isBlank()) {
            writeError(resp, HttpServletResponse.SC_BAD_REQUEST,
                    "INVALID_QUERY_PARAM", "Both 'base' and 'target' query parameters are required.");
            return;
        }
        if (!CaptureIdValidator.isValid(base) || !CaptureIdValidator.isValid(target)) {
            writeError(resp, HttpServletResponse.SC_BAD_REQUEST,
                    "INVALID_QUERY_PARAM", "Invalid captureId in compare parameters.");
            return;
        }
        String md = MarkdownReportExporter.exportCompare(store.compare(base, target));
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.setCharacterEncoding(StandardCharsets.UTF_8.name());
        resp.setContentType("text/markdown; charset=utf-8");
        resp.setHeader("Content-Disposition",
                "attachment; filename=\"scree-compare-" + base + "-vs-" + target + ".md\"");
        resp.getWriter().write(md);
    }

    private void handleImportJsonl(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String payload = readBoundedBody(req, MAX_IMPORT_BODY_BYTES);
        if (payload.isBlank()) {
            writeError(resp, HttpServletResponse.SC_BAD_REQUEST,
                    "INVALID_CAPTURE_FILE", "Uploaded JSONL file is empty.");
            return;
        }
        String detectedCaptureId = null;
        boolean foundAnyEvent = false;
        try (BufferedReader reader = new BufferedReader(new StringReader(payload))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                ScreeEvent ev;
                try {
                    ev = JsonlEventParser.parseLine(line);
                } catch (RuntimeException ignored) {
                    continue;
                }
                if (ev != null) {
                    foundAnyEvent = true;
                    if (ev instanceof CaptureStartEvent start && CaptureIdValidator.isValid(start.captureId())) {
                        detectedCaptureId = start.captureId();
                        break;
                    }
                    if (detectedCaptureId == null && CaptureIdValidator.isValid(ev.captureId())) {
                        detectedCaptureId = ev.captureId();
                    }
                }
            }
        }
        if (!foundAnyEvent) {
            writeError(resp, HttpServletResponse.SC_BAD_REQUEST,
                    "INVALID_CAPTURE_FILE", "No valid Scree JSONL events found in uploaded file.");
            return;
        }

        String candidate = detectedCaptureId != null ? detectedCaptureId : "import-" + System.currentTimeMillis();
        if (store.findCapture(candidate).isPresent()) {
            candidate = candidate + "-" + UUID.randomUUID().toString().substring(0, 6);
            if (candidate.length() > 128) {
                candidate = "import-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            }
        }

        Path dir = captureManager.capturesDir().resolve(candidate);
        Files.createDirectories(dir);
        Path eventsPath = dir.resolve("events.jsonl");
        Files.writeString(eventsPath, payload, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);

        store.reindex(candidate, eventsPath);
        String labelOverride = req.getParameter("label");
        if (labelOverride != null && !labelOverride.isBlank()) {
            store.updateCaptureMetadata(candidate, labelOverride.trim(), null);
        }
        CaptureSummaryView summary = store.findCapture(candidate).orElseThrow();
        writeJson(resp, HttpServletResponse.SC_CREATED, summary);
    }

    private Path resolveEventsPath(String captureId, Optional<CaptureSummaryView> existing) {
        if (existing.isPresent() && existing.get().eventsPath() != null && !existing.get().eventsPath().isBlank()) {
            return Path.of(existing.get().eventsPath());
        }
        return captureManager.capturesDir().resolve(captureId).resolve("events.jsonl");
    }

    private void handleTimeline(String captureId, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Long fromNanos = parseOptionalLong(req.getParameter("fromNanos"), "fromNanos");
        Long toNanos = parseOptionalLong(req.getParameter("toNanos"), "toNanos");
        String route = req.getParameter("route");
        String pool = req.getParameter("pool");
        boolean onlyContended = Boolean.parseBoolean(req.getParameter("onlyContended"));
        int limit = parseOptionalInt(req.getParameter("limit"), "limit", 2_000);
        if (fromNanos != null && toNanos != null && toNanos < fromNanos) {
            throw new IllegalArgumentException("toNanos must be greater than or equal to fromNanos");
        }
        var view = store.findTimeline(captureId, fromNanos, toNanos, route, pool, onlyContended, limit);
        if (view.isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        writeJson(resp, HttpServletResponse.SC_OK, TimelineResponse.from(view.get()));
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
        writeJson(resp, HttpServletResponse.SC_OK, LeaseDetailResponse.from(detail.get()));
    }

    private void handleSqlHotspots(String captureId, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Optional<CaptureSummaryView> capture = store.findCapture(captureId);
        if (capture.isEmpty()) {
            writeCaptureNotFound(resp, captureId);
            return;
        }
        String sortBy = req.getParameter("sortBy");
        int threshold = parseOptionalInt(req.getParameter("nPlusOneThreshold"), "nPlusOneThreshold",
                CaptureAnalyzer.DEFAULT_N_PLUS_ONE_THRESHOLD);
        var hotspots = store.findSqlHotspots(captureId, sortBy, threshold);
        writeJson(resp, HttpServletResponse.SC_OK,
                new SqlHotspotsResponse(capture.get().sqlFingerprintMode(), hotspots));
    }

    private static String[] splitPath(String path) {
        String trimmed = path.startsWith("/") ? path.substring(1) : path;
        if (trimmed.isEmpty()) {
            return new String[0];
        }
        return trimmed.split("/");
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

    private static String readBoundedBody(HttpServletRequest req) throws IOException {
        return readBoundedBody(req, MAX_REQUEST_BODY_BYTES);
    }

    private static String readBoundedBody(HttpServletRequest req, int maxBytes) throws IOException {
        InputStream in = req.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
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

    private void writeCaptureNotFound(HttpServletResponse resp, String captureId) throws IOException {
        writeError(resp, HttpServletResponse.SC_NOT_FOUND, "CAPTURE_NOT_FOUND",
                "Capture '" + captureId + "' does not exist in local capture store.");
    }

    private static void writeError(HttpServletResponse resp, int status, String code, String message) throws IOException {
        writeJson(resp, status, ErrorResponse.of(code, message));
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

    private static final class BodyTooLargeException extends RuntimeException {
        BodyTooLargeException(String message) {
            super(message);
        }
    }
}
