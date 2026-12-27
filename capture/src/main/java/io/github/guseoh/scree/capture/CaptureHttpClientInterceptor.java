package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.ExternalIoEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;
import java.net.URI;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Spring ClientHttpRequestInterceptor for RestClient / RestTemplate that captures outbound
 * HTTP calls as EXTERNAL_IO events without recording query strings, headers, or bodies.
 * When IDLE, performs a single volatile read and delegates immediately.
 */
public final class CaptureHttpClientInterceptor implements ClientHttpRequestInterceptor {
    private static final int MAX_PATH_LENGTH = 160;
    private final Supplier<CaptureSession> sessionSupplier;

    public CaptureHttpClientInterceptor(CaptureSession capture) {
        this(() -> capture);
    }

    public CaptureHttpClientInterceptor(CaptureController controller) {
        this(Objects.requireNonNull(controller, "controller")::current);
    }

    public CaptureHttpClientInterceptor(Supplier<CaptureSession> sessionSupplier) {
        this.sessionSupplier = Objects.requireNonNull(sessionSupplier, "sessionSupplier");
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        CaptureSession capture = CaptureSession.currentOrNull(sessionSupplier);
        CaptureSession.Observation call = capture == null ? null : capture.begin();
        if (call == null) {
            return execution.execute(request, body);
        }
        ClientHttpResponse response;
        try {
            response = execution.execute(request, body);
        } catch (IOException | RuntimeException | Error original) {
            recordCall(capture, call, request, null, original);
            throw original;
        }
        recordCall(capture, call, request, response, null);
        return response;
    }

    /** Never throws, so the application always receives the remote call's own outcome. */
    private static void recordCall(CaptureSession capture, CaptureSession.Observation call, HttpRequest request,
                                   ClientHttpResponse response, Throwable failure) {
        ExternalIoEvent event;
        try {
            Integer status = null;
            if (response != null) {
                try {
                    status = response.getStatusCode().value();
                } catch (IOException | RuntimeException ignored) {
                    // Do not disrupt response reading if status lookup throws.
                }
            }
            long end = capture.now();
            String method = request.getMethod() != null ? request.getMethod().name() : "OTHER";
            URI uri = request.getURI();
            String outcome = (failure == null && (status == null || status < 400)) ? "SUCCESS" : "FAILURE";
            event = new ExternalIoEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                    "EXTERNAL_IO", call.start(), end, end - call.start(),
                    call.threadId(), call.requestId(), call.transactionId(),
                    "HTTP", method, sanitizeHost(uri), sanitizePath(uri), status, outcome,
                    CaptureSession.safeError(failure)
            );
        } catch (Throwable measurementFailure) {
            capture.abandon(call);
            return;
        }
        capture.record(call, event, 0);
    }

    static String sanitizeHost(URI uri) {
        if (uri == null || uri.getHost() == null) {
            return "unknown";
        }
        int port = uri.getPort();
        return port > 0 ? uri.getHost() + ":" + port : uri.getHost();
    }

    static String sanitizePath(URI uri) {
        if (uri == null || uri.getRawPath() == null || uri.getRawPath().isBlank()) {
            return "/";
        }
        String raw = uri.getRawPath();
        return raw.length() <= MAX_PATH_LENGTH ? raw : raw.substring(0, MAX_PATH_LENGTH);
    }
}
