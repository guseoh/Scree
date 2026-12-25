package io.github.guseoh.scree.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.guseoh.scree.capture.CaptureController;
import io.github.guseoh.scree.capture.CaptureController.LockPollingConfig;
import io.github.guseoh.scree.capture.CaptureController.StartRequest;
import io.github.guseoh.scree.capture.CaptureSession;
import io.github.guseoh.scree.capture.InstrumentedDataSource;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import io.github.guseoh.scree.server.ScreeServer.ScreeServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ScreeServerIntegrationTest {
    private static final JsonMapper JSON = new JsonMapper();

    @TempDir Path temp;

    @Test
    void supportsFullRestLifecycleWebSocketLiveStreamingResyncCompareAndErrorContracts() throws Exception {
        Path homeDir = temp.resolve("scree-home");
        Path capturesDir = homeDir.resolve("captures");
        Files.createDirectories(capturesDir);

        try (CaptureController controller = new CaptureController(
                capturesDir, "demo-app", "HikariPool-1", 10,
                () -> new CaptureController.PoolMetrics(2, 0))) {

            HttpServer targetServer = startTargetStub(controller);
            String targetUrl = "http://127.0.0.1:" + targetServer.getAddress().getPort() + "/internal/scree";

            ScreeServerConfig config = new ScreeServerConfig(
                    "127.0.0.1", 0, homeDir, targetUrl, null, Duration.ofMillis(50));
            try (ScreeServer server = ScreeServer.start(config)) {
                HttpClient client = HttpClient.newHttpClient();
                String api = server.baseUrl() + "/api";

                // 1. Target status & config validation
                HttpResponse<String> statusResp = get(client, api + "/target/status");
                assertEquals(200, statusResp.statusCode());
                assertTrue(JSON.readTree(statusResp.body()).get("connected").asBoolean());

                HttpResponse<String> badTarget = put(client, api + "/target/config",
                        "{\"controlBaseUrl\":\"http://example.com/internal/scree\"}");
                assertEquals(400, badTarget.statusCode());
                assertEquals("INVALID_CAPTURE_CONFIG", JSON.readTree(badTarget.body()).get("errorCode").asString());

                // 2. Start capture #1 (N+1 workload) and connect WebSocket
                HttpResponse<String> start1 = post(client, api + "/captures/start",
                        "{\"label\":\"before-nplus1\",\"tags\":[\"k6\"],\"sqlFingerprintMode\":\"NORMALIZED\"}");
                assertEquals(202, start1.statusCode());
                String cap1 = JSON.readTree(start1.body()).get("captureId").asString();

                List<JsonNode> wsFrames = new CopyOnWriteArrayList<>();
                StringBuilder partialFrame = new StringBuilder();
                WebSocket ws = client.newWebSocketBuilder()
                        .buildAsync(URI.create(server.wsBaseUrl() + "/ws/captures/" + cap1 + "/live"),
                                new WebSocket.Listener() {
                                    @Override
                                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                                        partialFrame.append(data);
                                        if (last) {
                                            wsFrames.add(JSON.readTree(partialFrame.toString()));
                                            partialFrame.setLength(0);
                                        }
                                        webSocket.request(1);
                                        return CompletableFuture.completedFuture(null);
                                    }
                                })
                        .get(5, TimeUnit.SECONDS);

                waitFor(() -> wsFrames.stream().anyMatch(f -> "SNAPSHOT".equals(f.get("type").asString())),
                        "Expected initial SNAPSHOT frame");

                // Execute real JDBC lease with 6 repeated SQL statements
                CaptureSession session = controller.current();
                assertNotNull(session);
                DataSource ds = new InstrumentedDataSource(stubDataSource(), "HikariPool-1", session);
                runWorkload(ds, 6);

                waitFor(() -> wsFrames.stream().anyMatch(f -> "LIVE_TICK".equals(f.get("type").asString())
                                && f.get("newLeases").size() > 0),
                        "Expected LIVE_TICK with newLeases");
                waitFor(() -> wsFrames.stream().anyMatch(f -> "ALERT".equals(f.get("type").asString())
                                && "N_PLUS_ONE_DETECTED".equals(f.get("code").asString())),
                        "Expected N_PLUS_ONE_DETECTED alert");

                // Send RESYNC and confirm a fresh SNAPSHOT arrives
                long snapCountBefore = wsFrames.stream().filter(f -> "SNAPSHOT".equals(f.get("type").asString())).count();
                ws.sendText("{\"type\":\"RESYNC\"}", true).get(5, TimeUnit.SECONDS);
                waitFor(() -> wsFrames.stream().filter(f -> "SNAPSHOT".equals(f.get("type").asString())).count() > snapCountBefore,
                        "Expected fresh SNAPSHOT after RESYNC");

                // Stop capture #1
                HttpResponse<String> stop1 = post(client, api + "/captures/stop", "");
                assertEquals(200, stop1.statusCode());
                assertTrue(JSON.readTree(stop1.body()).get("ingested").asBoolean());
                waitFor(() -> wsFrames.stream().anyMatch(f -> "CAPTURE_COMPLETED".equals(f.get("type").asString())),
                        "Expected CAPTURE_COMPLETED frame");
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "done");

                // 3. Second capture for Compare (1 SQL query)
                HttpResponse<String> start2 = post(client, api + "/captures/start",
                        "{\"label\":\"after-fixed\",\"tags\":[\"after\"],\"sqlFingerprintMode\":\"NORMALIZED\"}");
                assertEquals(202, start2.statusCode());
                String cap2 = JSON.readTree(start2.body()).get("captureId").asString();
                runWorkload(new InstrumentedDataSource(stubDataSource(), "HikariPool-1", controller.current()), 1);
                assertEquals(200, post(client, api + "/captures/stop", "").statusCode());

                // 4. REST contract assertions
                HttpResponse<String> listResp = get(client, api + "/captures");
                assertEquals(200, listResp.statusCode());
                assertEquals(2, JSON.readTree(listResp.body()).get("captures").size());

                HttpResponse<String> patchResp = patch(client, api + "/captures/" + cap1,
                        "{\"label\":\"before-renamed\",\"tags\":[\"baseline\",\"nplus1\"]}");
                assertEquals(200, patchResp.statusCode());
                assertEquals("before-renamed", JSON.readTree(patchResp.body()).get("label").asString());
                Path metaPath = capturesDir.resolve(cap1).resolve("meta.json");
                assertTrue(Files.readString(metaPath, StandardCharsets.UTF_8).contains("before-renamed"));

                HttpResponse<String> overviewResp = get(client, api + "/captures/" + cap1 + "/overview");
                assertEquals(200, overviewResp.statusCode());
                JsonNode ov = JSON.readTree(overviewResp.body());
                assertEquals("COMPLETE", ov.get("completeness").asString());
                assertEquals(1, ov.get("kpis").get("totalLeases").asLong());
                assertEquals(1, ov.get("kpis").get("nPlusOneSuspectedLeases").asLong());
                assertEquals("HikariPool-1", ov.get("pool").get("poolName").asString());

                HttpResponse<String> timelineResp = get(client, api + "/captures/" + cap1 + "/timeline?fromNanos=0&limit=50");
                assertEquals(200, timelineResp.statusCode());
                JsonNode tl = JSON.readTree(timelineResp.body());
                assertFalse(tl.get("lanes").isEmpty());
                long leaseId = tl.get("lanes").get(0).get("leases").get(0).get("leaseId").asLong();

                HttpResponse<String> detailResp = get(client, api + "/captures/" + cap1 + "/leases/" + leaseId);
                assertEquals(200, detailResp.statusCode());
                assertTrue(JSON.readTree(detailResp.body()).get("slicesExactMatch").asBoolean());

                HttpResponse<String> locksResp = get(client, api + "/captures/" + cap1 + "/locks");
                assertEquals(200, locksResp.statusCode());
                assertTrue(JSON.readTree(locksResp.body()).has("polling"));

                HttpResponse<String> sqlResp = get(client, api + "/captures/" + cap1 + "/sql-hotspots?sortBy=nPlusOne&nPlusOneThreshold=5");
                assertEquals(200, sqlResp.statusCode());
                JsonNode sqlJson = JSON.readTree(sqlResp.body());
                assertEquals("NORMALIZED", sqlJson.get("sqlFingerprintMode").asString());
                assertEquals(1, sqlJson.get("hotspots").get(0).get("nPlusOneSuspectedLeases").asInt());

                HttpResponse<String> compareResp = get(client, api + "/compare?base=" + cap1 + "&target=" + cap2);
                assertEquals(200, compareResp.statusCode());
                assertEquals("before-renamed", JSON.readTree(compareResp.body()).get("base").get("label").asString());

                HttpResponse<String> perfettoResp = get(client, api + "/captures/" + cap1 + "/export/perfetto");
                assertEquals(200, perfettoResp.statusCode());
                assertTrue(perfettoResp.headers().firstValue("Content-Disposition").orElse("").contains("attachment"));
                assertTrue(JSON.readTree(perfettoResp.body()).has("traceEvents"));

                HttpResponse<String> reindexResp = post(client, api + "/captures/" + cap1 + "/reindex", "");
                assertEquals(200, reindexResp.statusCode());
                assertEquals("COMPLETE", JSON.readTree(reindexResp.body()).get("completeness").asString());

                // 5. Error contracts & security guards
                assertEquals(404, get(client, api + "/captures/missing-id/overview").statusCode());
                assertEquals(404, get(client, api + "/captures/" + cap1 + "/leases/99999").statusCode());
                assertEquals(400, get(client, api + "/compare?base=" + cap1).statusCode());
                assertEquals(409, post(client, api + "/captures/stop", "").statusCode());
                assertEquals(400, get(client, api + "/captures/bad%20id/overview").statusCode());
                assertEquals(413, put(client, api + "/target/config",
                        "{\"controlBaseUrl\":\"" + "a".repeat(1024 * 1024 + 32) + "\"}").statusCode());

                // Cross-origin REST CSRF & WebSocket CSWSH guards
                HttpResponse<String> crossOriginRest = client.send(
                        HttpRequest.newBuilder(URI.create(api + "/captures"))
                                .header("Origin", "https://evil.example")
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(403, crossOriginRest.statusCode());
                assertEquals("FORBIDDEN_ORIGIN", JSON.readTree(crossOriginRest.body()).get("errorCode").asString());

                HttpResponse<String> crossSiteFetch = client.send(
                        HttpRequest.newBuilder(URI.create(api + "/captures"))
                                .header("Sec-Fetch-Site", "cross-site")
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(403, crossSiteFetch.statusCode());

                HttpResponse<String> loopbackOriginRest = client.send(
                        HttpRequest.newBuilder(URI.create(api + "/captures"))
                                .header("Origin", "http://localhost:5173")
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, loopbackOriginRest.statusCode());

                assertThrows(Exception.class, () -> client.newWebSocketBuilder()
                        .header("Origin", "https://evil.example")
                        .buildAsync(URI.create(server.wsBaseUrl() + "/ws/captures/" + cap1 + "/live"),
                                new WebSocket.Listener() {})
                        .get(5, TimeUnit.SECONDS));

                // 6. Verify startup discovery + reindex preserves events_path AND Perfetto works from SQLite without raw JSONL
                String discoveredId = "discovered-cap-1";
                Path discoveredDir = capturesDir.resolve(discoveredId);
                Files.createDirectories(discoveredDir);
                Files.copy(capturesDir.resolve(cap2).resolve("events.jsonl"), discoveredDir.resolve("events.jsonl"));
                assertEquals(1, server.liveCaptureManager().discoverExistingCaptures());
                Files.delete(discoveredDir.resolve("events.jsonl"));
                HttpResponse<String> sqlitePerfetto = get(client, api + "/captures/" + discoveredId + "/export/perfetto");
                assertEquals(200, sqlitePerfetto.statusCode());
                assertTrue(JSON.readTree(sqlitePerfetto.body()).get("traceEvents").size() > 0);
                assertEquals(200, delete(client, api + "/captures/" + discoveredId).statusCode());
                assertFalse(Files.exists(discoveredDir));

                // 7. Non-JSON 200 target status returns connected=false cleanly (not 500)
                HttpServer htmlTarget = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                htmlTarget.createContext("/internal/scree/status", ex -> {
                    byte[] body = "<html>not json</html>".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, body.length);
                    ex.getResponseBody().write(body);
                    ex.close();
                });
                htmlTarget.start();
                try {
                    HttpResponse<String> htmlResp = put(client, api + "/target/config",
                            "{\"controlBaseUrl\":\"http://127.0.0.1:" + htmlTarget.getAddress().getPort() + "/internal/scree\"}");
                    assertEquals(200, htmlResp.statusCode());
                    assertFalse(JSON.readTree(htmlResp.body()).get("connected").asBoolean());
                    // Restore original target for step 8
                    put(client, api + "/target/config", "{\"controlBaseUrl\":\"" + targetUrl + "\"}");
                } finally {
                    htmlTarget.stop(0);
                }

                // 8. Delete capture & verify directory removal
                HttpResponse<String> delResp = delete(client, api + "/captures/" + cap2);
                assertEquals(200, delResp.statusCode());
                assertFalse(Files.exists(capturesDir.resolve(cap2)));
                assertEquals(404, get(client, api + "/captures/" + cap2 + "/overview").statusCode());

                // 9. Demo seed endpoint generates realistic Before/After pair analyzable across all views
                HttpResponse<String> demoResp = post(client, api + "/demo/seed", "");
                assertEquals(200, demoResp.statusCode());
                assertEquals(2, JSON.readTree(demoResp.body()).get("captures").size());
                HttpResponse<String> demoOverview = get(client, api + "/captures/demo-checkout-before/overview");
                assertEquals(200, demoOverview.statusCode());
                JsonNode demoOvJson = JSON.readTree(demoOverview.body());
                assertTrue(demoOvJson.get("kpis").get("lockWaitObservations").asLong() > 0);
                assertTrue(demoOvJson.get("kpis").get("nPlusOneSuspectedLeases").asLong() > 0);
                assertTrue(demoOvJson.get("kpis").get("osivExtendedLeases").asLong() > 0);
                assertEquals(200, get(client, api + "/compare?base=demo-checkout-before&target=demo-checkout-after").statusCode());

                // 10. Stop target -> verify 502 TARGET_APP_UNREACHABLE
                targetServer.stop(0);
                HttpResponse<String> unreachable = post(client, api + "/captures/start", "{}");
                assertEquals(502, unreachable.statusCode());
                assertEquals("TARGET_APP_UNREACHABLE", JSON.readTree(unreachable.body()).get("errorCode").asString());
            } finally {
                targetServer.stop(0);
            }
        }
    }

    private static void runWorkload(DataSource ds, int repeats) throws Exception {
        try (Connection conn = ds.getConnection()) {
            for (int i = 0; i < repeats; i++) {
                try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM order_items WHERE order_id = " + (i + 1))) {
                    ps.executeQuery();
                }
            }
            conn.commit();
        }
    }

    private static HttpServer startTargetStub(CaptureController controller) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/internal/scree/status", ex -> writeJson(ex, 200, controller.status()));
        http.createContext("/internal/scree/captures/start", ex -> {
            try {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                JsonNode root = body.isBlank() ? JSON.createObjectNode() : JSON.readTree(body);
                String label = root.hasNonNull("label") ? root.get("label").asString() : "capture";
                var res = controller.start(new StartRequest(label, List.of(), null, null,
                        SqlFingerprintMode.NORMALIZED, new LockPollingConfig(false, null)));
                writeJson(ex, 202, res);
            } catch (CaptureController.CaptureAlreadyRunningException e) {
                writeJson(ex, 409, Map.of("errorCode", "CAPTURE_ALREADY_RUNNING", "message", e.getMessage(), "details", Map.of()));
            }
        });
        http.createContext("/internal/scree/captures/stop", ex -> {
            try {
                var stop = controller.stop();
                writeJson(ex, 200, Map.of(
                        "captureId", stop.captureId(),
                        "state", stop.state(),
                        "completeness", stop.completeness(),
                        "summary", Map.of(
                                "observedEvents", stop.summary().observed(),
                                "writtenEvents", stop.summary().written(),
                                "droppedEvents", stop.summary().dropped(),
                                "unwrittenEvents", stop.summary().unwritten(),
                                "openLeases", stop.summary().openLeases(),
                                "writerFailed", stop.summary().writerFailed(),
                                "drainTimedOut", stop.summary().drainTimedOut()
                        )));
            } catch (CaptureController.NoActiveCaptureException e) {
                writeJson(ex, 409, Map.of("errorCode", "NO_ACTIVE_CAPTURE", "message", e.getMessage(), "details", Map.of()));
            }
        });
        http.start();
        return http;
    }

    private static void writeJson(HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static void waitFor(java.util.function.BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(condition.getAsBoolean(), message);
    }

    private static HttpResponse<String> get(HttpClient c, String url) throws Exception {
        return c.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient c, String url, String body) throws Exception {
        return c.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> put(HttpClient c, String url, String body) throws Exception {
        return c.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> patch(HttpClient c, String url, String body) throws Exception {
        return c.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> delete(HttpClient c, String url) throws Exception {
        return c.send(HttpRequest.newBuilder(URI.create(url)).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static DataSource stubDataSource() {
        AtomicInteger ids = new AtomicInteger();
        return new DataSource() {
            @Override
            public Connection getConnection() {
                PreparedStatement ps = (PreparedStatement) Proxy.newProxyInstance(
                        PreparedStatement.class.getClassLoader(),
                        new Class<?>[]{PreparedStatement.class},
                        (p, m, a) -> switch (m.getName()) {
                            case "executeQuery", "close" -> null;
                            default -> null;
                        });
                return (Connection) Proxy.newProxyInstance(
                        Connection.class.getClassLoader(),
                        new Class<?>[]{Connection.class},
                        (p, m, a) -> switch (m.getName()) {
                            case "unwrap" -> throw new SQLException("not mysql");
                            case "prepareStatement" -> ps;
                            case "commit", "close" -> null;
                            case "hashCode" -> ids.incrementAndGet();
                            default -> null;
                        });
            }

            @Override public Connection getConnection(String u, String p) { return getConnection(); }
            @Override public PrintWriter getLogWriter() { return null; }
            @Override public void setLogWriter(PrintWriter out) {}
            @Override public void setLoginTimeout(int seconds) {}
            @Override public int getLoginTimeout() { return 0; }
            @Override public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
            @Override public <T> T unwrap(Class<T> iface) throws SQLException { throw new SQLException(); }
            @Override public boolean isWrapperFor(Class<?> iface) { return false; }
        };
    }
}
