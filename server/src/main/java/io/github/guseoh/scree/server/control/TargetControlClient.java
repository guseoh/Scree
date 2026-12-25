package io.github.guseoh.scree.server.control;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Loopback-only HTTP client proxying control commands to the target Spring Boot app's
 * /internal/scree endpoints without blocking DNS lookups or allowing query/fragment injection.
 */
public final class TargetControlClient implements AutoCloseable {
    public static final String DEFAULT_CONTROL_BASE_URL = "http://127.0.0.1:8080/internal/scree";
    private static final JsonMapper JSON = new JsonMapper();

    private final AtomicReference<URI> controlBaseUrl;
    private final HttpClient httpClient;

    public TargetControlClient(String initialBaseUrl) {
        this.controlBaseUrl = new AtomicReference<>(validateLoopbackUri(
                initialBaseUrl == null || initialBaseUrl.isBlank() ? DEFAULT_CONTROL_BASE_URL : initialBaseUrl));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
    }

    public URI controlBaseUrl() {
        return controlBaseUrl.get();
    }

    public URI setControlBaseUrl(String rawUrl) {
        URI validated = validateLoopbackUri(rawUrl);
        controlBaseUrl.set(validated);
        return validated;
    }

    public TargetStatusResult fetchStatus() {
        URI base = controlBaseUrl.get();
        HttpRequest req = HttpRequest.newBuilder(endpoint(base, "/status"))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
        try {
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                try {
                    JsonNode parsed = JSON.readTree(resp.body());
                    if (parsed == null || !parsed.isObject()) {
                        return new TargetStatusResult(false, base.toString(), null,
                                "Target returned non-object JSON payload.");
                    }
                    return new TargetStatusResult(true, base.toString(), parsed, null);
                } catch (RuntimeException parseErr) {
                    return new TargetStatusResult(false, base.toString(), null,
                            "Target returned invalid JSON: " + parseErr.getMessage());
                }
            }
            return new TargetStatusResult(false, base.toString(), null,
                    "Target returned HTTP " + resp.statusCode() + ": " + resp.body());
        } catch (IOException e) {
            return new TargetStatusResult(false, base.toString(), null, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new TargetStatusResult(false, base.toString(), null, "Interrupted");
        }
    }

    public ProxyResponse startCapture(String rawBody) {
        URI base = controlBaseUrl.get();
        String payload = (rawBody == null || rawBody.isBlank()) ? "{}" : rawBody;
        HttpRequest req = HttpRequest.newBuilder(endpoint(base, "/captures/start"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        return sendProxy(base, req);
    }

    public ProxyResponse stopCapture() {
        URI base = controlBaseUrl.get();
        HttpRequest req = HttpRequest.newBuilder(endpoint(base, "/captures/stop"))
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        return sendProxy(base, req);
    }

    private ProxyResponse sendProxy(URI base, HttpRequest req) {
        try {
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            return new ProxyResponse(resp.statusCode(), resp.body());
        } catch (IOException e) {
            throw new TargetUnreachableException("Unable to reach target control endpoint at " + base + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TargetUnreachableException("Interrupted while contacting target control endpoint at " + base, e);
        }
    }

    private static URI endpoint(URI base, String subPath) {
        String s = base.toString();
        if (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return URI.create(s + subPath);
    }

    public static URI validateLoopbackUri(String rawUrl) {
        Objects.requireNonNull(rawUrl, "controlBaseUrl");
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("controlBaseUrl must not be blank");
        }
        URI uri = URI.create(trimmed);
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("controlBaseUrl must use http or https");
        }
        if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("controlBaseUrl must not contain userinfo, query, or fragment");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("controlBaseUrl must specify a host");
        }
        if (!isLiteralLoopbackHost(host)) {
            throw new IllegalArgumentException("controlBaseUrl must point to a literal loopback address (localhost/127.0.0.1/::1)");
        }
        String normalized = uri.toString();
        if (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return URI.create(normalized);
    }

    private static boolean isLiteralLoopbackHost(String host) {
        String clean = host;
        if (clean.startsWith("[") && clean.endsWith("]")) {
            clean = clean.substring(1, clean.length() - 1);
        }
        if ("localhost".equalsIgnoreCase(clean) || "127.0.0.1".equals(clean)
                || "::1".equals(clean) || "0:0:0:0:0:0:0:1".equals(clean)) {
            return true;
        }
        if (clean.startsWith("127.")) {
            String[] parts = clean.split("\\.");
            if (parts.length == 4) {
                for (String p : parts) {
                    try {
                        int octet = Integer.parseInt(p);
                        if (octet < 0 || octet > 255) {
                            return false;
                        }
                    } catch (NumberFormatException ignored) {
                        return false;
                    }
                }
                return true;
            }
        }
        return false;
    }

    @Override
    public void close() {
        httpClient.close();
    }

    public record TargetStatusResult(boolean connected, String controlBaseUrl, JsonNode status, String error) {}

    public record ProxyResponse(int statusCode, String body) {}

    public static final class TargetUnreachableException extends RuntimeException {
        public TargetUnreachableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
