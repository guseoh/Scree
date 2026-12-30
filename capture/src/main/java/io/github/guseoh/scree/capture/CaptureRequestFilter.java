package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.HttpRequestEvent;
import io.github.guseoh.scree.core.event.ScreeEvent;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.DispatcherType;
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
    private static final String PENDING = CaptureRequestFilter.class.getName() + ".pending";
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
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getDispatcherType() == DispatcherType.ERROR) {
            finishErrorDispatch(request, response, chain);
            return;
        }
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

    private static void finishErrorDispatch(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws IOException, ServletException {
        Pending pending = null;
        try {
            if (request.getAttribute(PENDING) instanceof Pending value) pending = value;
        } catch (Throwable ignored) {
            // A missing dispatch is handled when the capture closes.
        }
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } finally {
            if (pending != null && !pending.async) pending.finish(response, completed);
        }
    }

    private static void recordRequest(CaptureSession capture, CaptureSession.Observation call,
                                      HttpServletRequest request, HttpServletResponse response, Throwable failure) {
        try {
            long end = capture.now();
            String method = request.getMethod();
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            String route = pattern instanceof String matched ? matched : null;
            boolean async = request.isAsyncStarted();
            boolean defer = async || (failure != null && !response.isCommitted());
            int status = defer ? 0 : response.getStatus();
            var event = new HttpRequestEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(),
                    "HTTP_REQUEST", call.start(), end, end - call.start(),
                    call.threadId(), call.requestId(), call.transactionId(),
                    METHODS.contains(method) ? method : "OTHER", route, status,
                    failure == null && status >= 100 && status < 400 ? "SUCCESS" : "FAILURE",
                    CaptureSession.safeError(failure));
            if (!defer) {
                capture.record(call, event, 0);
                return;
            }
            var pending = new Pending(capture, call, async);
            capture.deferHttp(call, event);
            try {
                request.setAttribute(PENDING, pending);
                if (async) request.getAsyncContext().addListener(pending, request, response);
            } catch (Throwable ignored) {
                pending.finish(response, false);
            }
        } catch (Throwable ignored) {
            capture.abandon(call);
        }
    }

    private static final class Pending implements AsyncListener {
        private final CaptureSession capture;
        private final CaptureSession.Observation call;
        private final boolean async;
        private volatile Throwable failure;

        Pending(CaptureSession capture, CaptureSession.Observation call, boolean async) {
            this.capture = capture;
            this.call = call;
            this.async = async;
        }

        void finish(HttpServletResponse response, boolean completed) {
            int status = 0;
            try {
                if (completed || response.isCommitted()) status = response.getStatus();
            } catch (Throwable ignored) {
                // Unknown status must not mask the original exception.
            }
            capture.finishHttp(call, status, failure);
        }

        @Override public void onComplete(AsyncEvent event) {
            finish((HttpServletResponse) event.getSuppliedResponse(), true);
        }

        @Override public void onError(AsyncEvent event) { failure = event.getThrowable(); }

        @Override public void onTimeout(AsyncEvent event) { failure = new IOException("Async timeout"); }

        @Override public void onStartAsync(AsyncEvent event) {
            try {
                event.getAsyncContext().addListener(this, event.getSuppliedRequest(), event.getSuppliedResponse());
            } catch (Throwable ignored) {
                capture.finishHttp(call, 0, failure);
            }
        }
    }
}
