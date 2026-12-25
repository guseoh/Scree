package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpResponse;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CaptureHttpClientInterceptorTest {

    @Test
    void passesThroughWhenIdleAndRecordsSanitizedExternalIoWhenCapturing(@TempDir Path tempDir) throws Exception {
        try (CaptureController controller = new CaptureController(
                tempDir, "test-app", "hikari-main", 4,
                CaptureController.PoolMetricsSupplier.NONE, Duration.ofSeconds(3))) {
            CaptureHttpClientInterceptor interceptor = new CaptureHttpClientInterceptor(controller);

            HttpRequest req = fakeRequest(HttpMethod.POST,
                    URI.create("https://pg.payments.example:8443/v1/charges?apiKey=secret123&token=xyz"));

            // 1. IDLE: executes directly without writing any file
            ClientHttpResponse idleResp = interceptor.intercept(req, new byte[0], (r, b) -> fakeResponse(HttpStatus.OK));
            assertEquals(200, idleResp.getStatusCode().value());

            // 2. CAPTURING: records ExternalIoEvent with query string stripped
            CaptureController.StartResult started = controller.start(new CaptureController.StartRequest(
                    "http-io-test", List.of("test"), null, 256, SqlFingerprintMode.NORMALIZED, null));
            CaptureSession session = controller.current();
            assertNotNull(session);
            CaptureContext.State prev = session.context.enterRequest(7L);
            try {
                ClientHttpResponse capResp = interceptor.intercept(req, new byte[0], (r, b) -> fakeResponse(HttpStatus.CREATED));
                assertEquals(201, capResp.getStatusCode().value());
            } finally {
                session.context.leaveRequest(prev);
            }
            controller.stop();

            String jsonl = Files.readString(Path.of(started.eventsPath()));
            assertTrue(jsonl.contains("\"type\":\"EXTERNAL_IO\""));
            assertTrue(jsonl.contains("\"targetHost\":\"pg.payments.example:8443\""));
            assertTrue(jsonl.contains("\"targetPath\":\"/v1/charges\""));
            assertTrue(jsonl.contains("\"httpStatus\":201"));
            assertTrue(jsonl.contains("\"requestId\":7"));
            assertFalse(jsonl.contains("secret123"), "Query string secrets must never be recorded");
            assertFalse(jsonl.contains("token=xyz"), "Query string tokens must never be recorded");
        }
    }

    private static HttpRequest fakeRequest(HttpMethod method, URI uri) {
        return new HttpRequest() {
            @Override public HttpMethod getMethod() { return method; }
            @Override public URI getURI() { return uri; }
            @Override public Map<String, Object> getAttributes() { return Map.of(); }
            @Override public HttpHeaders getHeaders() { return new HttpHeaders(); }
        };
    }

    private static ClientHttpResponse fakeResponse(HttpStatus status) {
        return new ClientHttpResponse() {
            @Override public HttpStatus getStatusCode() { return status; }
            @Override public String getStatusText() { return status.getReasonPhrase(); }
            @Override public void close() {}
            @Override public InputStream getBody() { return new ByteArrayInputStream(new byte[0]); }
            @Override public HttpHeaders getHeaders() { return new HttpHeaders(); }
        };
    }
}
