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
        CaptureSession capture = sessionSupplier.get();
        if (capture == null) {
            return execution.execute(request, body);
        }
        CaptureSession.Observation call = capture.begin();
        if (call == null) {
            return execution.execute(request, body);
        }

        String method = request.getMethod() != null ? request.getMethod().name() : "OTHER";
        URI uri = request.getURI();
        String host = sanitizeHost(uri);
        String path = sanitizePath(uri);

        Integer status = null;
        Throwable failure = null;
        try {
            ClientHttpResponse response = execution.execute(request, body);
            try {
                status = response.getStatusCode().value();
            } catch (IOException | RuntimeException ignored) {
                // Do not disrupt response reading if status lookup throws.
            }
            return response;
        } catch (IOException | RuntimeException | Error original) {
            failure = original;
            throw original;
        } finally {
            boolean recorded = false;
            try {
                long end = capture.now();
                String outcome = (failure == null && (status == null || status < 400)) ? "SUCCESS" : "FAILURE";
                capture.record(call, new ExternalIoEvent(
                        ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                        "EXTERNAL_IO", call.start(), end, end - call.start(),
                        call.threadId(), call.requestId(), call.transactionId(),
                        "HTTP", method, host, path, status, outcome, CaptureSession.safeError(failure)
                ), 0);
                recorded = true;
            } finally {
                if (!recorded) {
                    capture.cancel(call);
                }
            }
        }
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
