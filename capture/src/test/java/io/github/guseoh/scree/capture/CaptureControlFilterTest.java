package io.github.guseoh.scree.capture;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CaptureControlFilterTest {
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path temp;

    @Test
    void handlesStatusStartConflictAndStopLifecycleOnLoopback() throws Exception {
        try (CaptureController controller = new CaptureController(
                temp, "test-app", "hikari-1", 10,
                () -> new CaptureController.PoolMetrics(3, 0), Duration.ofSeconds(3))) {
            CaptureControlFilter filter = new CaptureControlFilter(
                    controller, CaptureControlFilter.DEFAULT_BASE_PATH, true, false, false);

            ResponseResult status = invoke(filter, "GET", "/internal/scree/status", "127.0.0.1", "");
            assertEquals(200, status.status());
            assertEquals("IDLE", status.json().path("state").asString());
            assertEquals(3, status.json().path("activeConnections").asInt());

            ResponseResult start = invoke(filter, "POST", "/internal/scree/captures/start", "127.0.0.1",
                    """
                    {"label":"peak","tags":["k6"],"sqlFingerprintMode":"NORMALIZED","lockPolling":{"enabled":true,"intervalMs":50}}
                    """);
            assertEquals(202, start.status());
            assertEquals("CAPTURING", start.json().path("state").asString());
            String captureId = start.json().path("captureId").asString();

            ResponseResult duplicate = invoke(filter, "POST", "/internal/scree/captures/start", "127.0.0.1", "{}");
            assertEquals(409, duplicate.status());
            assertEquals("CAPTURE_ALREADY_RUNNING", duplicate.json().path("errorCode").asString());

            ResponseResult stop = invoke(filter, "POST", "/internal/scree/captures/stop", "127.0.0.1", "");
            assertEquals(200, stop.status());
            assertEquals(captureId, stop.json().path("captureId").asString());
            assertEquals("COMPLETE", stop.json().path("completeness").asString());

            ResponseResult stopAgain = invoke(filter, "POST", "/internal/scree/captures/stop", "127.0.0.1", "");
            assertEquals(409, stopAgain.status());
            assertEquals("NO_ACTIVE_CAPTURE", stopAgain.json().path("errorCode").asString());

            ResponseResult invalid = invoke(filter, "POST", "/internal/scree/captures/start", "127.0.0.1",
                    """
                    {"durationSeconds":-5}
                    """);
            assertEquals(400, invalid.status());
            assertEquals("INVALID_CAPTURE_CONFIG", invalid.json().path("errorCode").asString());

            ResponseResult hugeCap = invoke(filter, "POST", "/internal/scree/captures/start", "127.0.0.1",
                    """
                    {"bufferCapacity":2000000000}
                    """);
            assertEquals(400, hugeCap.status());
            assertEquals("INVALID_CAPTURE_CONFIG", hugeCap.json().path("errorCode").asString());

            ResponseResult badRoot = invoke(filter, "POST", "/internal/scree/captures/start", "127.0.0.1", "[]");
            assertEquals(400, badRoot.status());
            assertEquals("INVALID_CAPTURE_CONFIG", badRoot.json().path("errorCode").asString());
        }
    }

    @Test
    void enforcesLoopbackAndProductionGuardsAndPassThroughWhenDisabled() throws Exception {
        try (CaptureController controller = new CaptureController(
                temp, "test-app", "hikari-1", 10, CaptureController.PoolMetricsSupplier.NONE)) {
            CaptureControlFilter loopbackOnly = new CaptureControlFilter(
                    controller, "/internal/scree", true, false, false);
            ResponseResult remote = invoke(loopbackOnly, "GET", "/internal/scree/status", "203.0.113.10", "");
            assertEquals(403, remote.status());
            assertEquals("LOCALHOST_ONLY", remote.json().path("errorCode").asString());

            ResponseResult ipv6 = invoke(loopbackOnly, "GET", "/internal/scree/status", "::1", "");
            assertEquals(200, ipv6.status());

            CaptureControlFilter prodBlocked = new CaptureControlFilter(
                    controller, "/internal/scree", true, true, false);
            ResponseResult prod = invoke(prodBlocked, "GET", "/internal/scree/status", "127.0.0.1", "");
            assertEquals(403, prod.status());
            assertEquals("CONTROL_DISABLED_IN_PROD", prod.json().path("errorCode").asString());

            CaptureControlFilter disabled = new CaptureControlFilter(
                    controller, "/internal/scree", false, false, false);
            ResponseResult pass = invoke(disabled, "GET", "/internal/scree/status", "203.0.113.10", "");
            assertTrue(pass.chainCalled());

            // Origin & Sec-Fetch-Site CSRF guards
            ResponseResult evilOrigin = invoke(loopbackOnly, "POST", "/internal/scree/captures/start",
                    "127.0.0.1", "{}", Map.of("Origin", "https://evil.example"));
            assertEquals(403, evilOrigin.status());
            assertEquals("FORBIDDEN_ORIGIN", evilOrigin.json().path("errorCode").asString());

            ResponseResult nullOrigin = invoke(loopbackOnly, "POST", "/internal/scree/captures/start",
                    "127.0.0.1", "{}", Map.of("Origin", "null"));
            assertEquals(403, nullOrigin.status());
            assertEquals("FORBIDDEN_ORIGIN", nullOrigin.json().path("errorCode").asString());

            ResponseResult crossSite = invoke(loopbackOnly, "POST", "/internal/scree/captures/start",
                    "127.0.0.1", "{}", Map.of("Sec-Fetch-Site", "cross-site"));
            assertEquals(403, crossSite.status());
            assertEquals("FORBIDDEN_ORIGIN", crossSite.json().path("errorCode").asString());

            ResponseResult localOrigin = invoke(loopbackOnly, "GET", "/internal/scree/status",
                    "127.0.0.1", "", Map.of("Origin", "http://localhost:19420", "Sec-Fetch-Site", "same-site"));
            assertEquals(200, localOrigin.status());
        }
    }

    private static ResponseResult invoke(CaptureControlFilter filter, String method, String uri,
                                         String remoteAddr, String body) throws Exception {
        return invoke(filter, method, uri, remoteAddr, body, Map.of());
    }

    private static ResponseResult invoke(CaptureControlFilter filter, String method, String uri,
                                         String remoteAddr, String body, Map<String, String> headers) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream stream = new ByteArrayInputStream(bytes);
        AtomicInteger status = new AtomicInteger(200);
        StringWriter writer = new StringWriter();
        PrintWriter printWriter = new PrintWriter(writer);
        AtomicBoolean chainCalled = new AtomicBoolean();

        ServletInputStream input = new ServletInputStream() {
            @Override public boolean isFinished() { return stream.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener readListener) {}
            @Override public int read() { return stream.read(); }
        };

        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "getMethod" -> method;
                    case "getRequestURI" -> uri;
                    case "getRemoteAddr" -> remoteAddr;
                    case "getInputStream" -> input;
                    case "getHeader" -> headers.get(args[0]);
                    case "getAttribute" -> null;
                    case "setAttribute", "removeAttribute" -> null;
                    case "getDispatcherType" -> jakarta.servlet.DispatcherType.REQUEST;
                    default -> null;
                });

        HttpServletResponse res = (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "setStatus" -> { status.set((int) args[0]); yield null; }
                    case "getStatus" -> status.get();
                    case "getWriter" -> printWriter;
                    case "setCharacterEncoding", "setContentType" -> null;
                    default -> null;
                });

        FilterChain chain = (r, s) -> chainCalled.set(true);
        filter.doFilter(req, res, chain);
        printWriter.flush();
        JsonNode json = writer.toString().isBlank() ? null : JSON.readTree(writer.toString());
        return new ResponseResult(status.get(), json, chainCalled.get());
    }

    private record ResponseResult(int status, JsonNode json, boolean chainCalled) {}
}
