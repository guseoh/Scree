package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.HttpRequestEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

public final class CaptureRequestFilter extends OncePerRequestFilter {
    private static final Set<String> METHODS = Set.of(
            "GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE", "CONNECT");
    private final Supplier<CaptureSession> sessionSupplier;
    private final String excludedPrefix;

    public CaptureRequestFilter(CaptureSession capture) {
        this(() -> capture, CaptureControlFilter.DEFAULT_BASE_PATH);
    }

    public CaptureRequestFilter(CaptureController controller) {
        this(Objects.requireNonNull(controller, "controller")::current, CaptureControlFilter.DEFAULT_BASE_PATH);
    }

    public CaptureRequestFilter(CaptureController controller, String excludedPrefix) {
        this(Objects.requireNonNull(controller, "controller")::current, excludedPrefix);
    }

    public CaptureRequestFilter(Supplier<CaptureSession> sessionSupplier) {
        this(sessionSupplier, CaptureControlFilter.DEFAULT_BASE_PATH);
    }

    public CaptureRequestFilter(Supplier<CaptureSession> sessionSupplier, String excludedPrefix) {
        this.sessionSupplier = Objects.requireNonNull(sessionSupplier, "sessionSupplier");
        this.excludedPrefix = CaptureControlFilter.normalizeBasePath(excludedPrefix);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        try {
            String path = CaptureControlFilter.stripContextPath(request);
            return path.equals(excludedPrefix) || path.startsWith(excludedPrefix + "/");
        } catch (Throwable failure) {
            return true; // serve the request without observing it
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        CaptureSession capture = CaptureSession.currentOrNull(sessionSupplier);
        if (capture == null) {
            chain.doFilter(request, response);
            return;
        }
        CaptureContext.State previous;
        try {
            previous = capture.context.enterRequest(capture.id());
        } catch (Throwable measurementFailure) {
            capture.observationFailed();
            chain.doFilter(request, response);
            return;
        }
        CaptureSession.Observation call = capture.begin();
        Throwable failure = null;
        try {
            chain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException | Error original) {
            failure = original;
            throw original;
        } finally {
            capture.context.leaveRequest(previous);
            if (call != null) {
                recordRequest(capture, call, request, response, failure);
            }
        }
    }

    /** Never throws, so the response or the application's own exception always reaches the container. */
    private static void recordRequest(CaptureSession capture, CaptureSession.Observation call,
                                      HttpServletRequest request, HttpServletResponse response, Throwable failure) {
        HttpRequestEvent event;
        try {
            long end = capture.now();
            String method = request.getMethod();
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            String route = pattern instanceof String matched ? matched : null;
            int status = response.getStatus();
            event = new HttpRequestEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                    "HTTP_REQUEST", call.start(), end, end - call.start(),
                    call.threadId(), call.requestId(), call.transactionId(),
                    METHODS.contains(method) ? method : "OTHER",
                    route,
                    status,
                    failure == null && status < 400 ? "SUCCESS" : "FAILURE",
                    CaptureSession.safeError(failure)
            );
        } catch (Throwable measurementFailure) {
            capture.abandon(call);
            return;
        }
        capture.record(call, event, 0);
    }
}
