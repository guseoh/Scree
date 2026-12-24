package io.github.guseoh.scree.capture;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class CaptureRequestFilter extends OncePerRequestFilter {
    private static final Set<String> METHODS = Set.of(
            "GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE", "CONNECT");
    private final CaptureSession capture;

    public CaptureRequestFilter(CaptureSession capture) {
        this.capture = capture;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        CaptureContext.State previous = capture.context.enterRequest(capture.id());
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
                long end = capture.now();
                Map<String, Object> attributes = new LinkedHashMap<>();
                String method = request.getMethod();
                attributes.put("httpMethod", METHODS.contains(method) ? method : "OTHER");
                Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                if (pattern instanceof String route) {
                    attributes.put("route", route);
                }
                attributes.put("httpStatus", response.getStatus());
                attributes.put("outcome", failure == null && response.getStatus() < 400 ? "SUCCESS" : "FAILURE");
                capture.record(call, end, "HTTP_REQUEST", attributes, failure, 0);
            }
        }
    }
}
