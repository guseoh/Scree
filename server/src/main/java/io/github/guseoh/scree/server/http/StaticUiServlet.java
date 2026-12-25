package io.github.guseoh.scree.server.http;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;

/** Serves the built scree-ui SPA from an external directory or bundled classpath /static/ resources. */
public final class StaticUiServlet extends HttpServlet {
    private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
            Map.entry(".html", "text/html; charset=utf-8"),
            Map.entry(".js", "application/javascript; charset=utf-8"),
            Map.entry(".mjs", "application/javascript; charset=utf-8"),
            Map.entry(".css", "text/css; charset=utf-8"),
            Map.entry(".svg", "image/svg+xml"),
            Map.entry(".png", "image/png"),
            Map.entry(".ico", "image/x-icon"),
            Map.entry(".json", "application/json; charset=utf-8"),
            Map.entry(".woff2", "font/woff2"),
            Map.entry(".map", "application/json; charset=utf-8")
    );

    private static final String FALLBACK_HTML = """
            <!doctype html>
            <html lang="en">
            <head><meta charset="utf-8"><title>Scree Server</title></head>
            <body style="font-family:system-ui,sans-serif;background:#0F1419;color:#E6EDF3;padding:2rem">
              <h1>Scree server is running</h1>
              <p>UI bundle was not found. Build <code>ui/</code> with <code>npm run build</code> or start Vite dev server on <code>:5173</code>.</p>
            </body>
            </html>
            """;

    private final Path externalUiDir;

    public StaticUiServlet(Path externalUiDir) {
        this.externalUiDir = externalUiDir == null ? null : externalUiDir.toAbsolutePath().normalize();
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String servletPath = req.getServletPath();
        String pathInfo = req.getPathInfo();
        String uriPath = (servletPath == null ? "" : servletPath) + (pathInfo == null ? "" : pathInfo);
        if (uriPath.isEmpty()) {
            uriPath = "/";
        }
        if (hasUnsafeSegments(uriPath)) {
            resp.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }

        String relative = uriPath.startsWith("/") ? uriPath.substring(1) : uriPath;
        if (relative.isEmpty()) {
            relative = "index.html";
        }

        try {
            if (tryServe(relative, resp)) {
                return;
            }
            // SPA history fallback for client-side routes without a static file extension.
            if (!hasExtension(relative) && tryServe("index.html", resp)) {
                return;
            }
        } catch (InvalidPathException badPath) {
            resp.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }

        if ("index.html".equals(relative) || !hasExtension(relative)) {
            resp.setStatus(HttpServletResponse.SC_OK);
            resp.setContentType("text/html; charset=utf-8");
            resp.getOutputStream().write(FALLBACK_HTML.getBytes(StandardCharsets.UTF_8));
            return;
        }
        resp.sendError(HttpServletResponse.SC_NOT_FOUND);
    }

    private static boolean hasUnsafeSegments(String uriPath) {
        if (uriPath.indexOf('\0') >= 0 || uriPath.indexOf('\\') >= 0) {
            return true;
        }
        String lower = uriPath.toLowerCase();
        if (lower.contains("%2e%2e") || lower.contains("%2f") || lower.contains("%5c")) {
            return true;
        }
        for (String seg : uriPath.split("/")) {
            if ("..".equals(seg)) {
                return true;
            }
        }
        return false;
    }

    private boolean tryServe(String relative, HttpServletResponse resp) throws IOException {
        if (externalUiDir != null && Files.isDirectory(externalUiDir)) {
            Path realRoot = externalUiDir.toRealPath();
            Path candidate = externalUiDir.resolve(relative).normalize();
            if (candidate.startsWith(externalUiDir) && Files.isRegularFile(candidate)) {
                Path realCandidate = candidate.toRealPath();
                if (!realCandidate.startsWith(realRoot)) {
                    return false;
                }
                resp.setStatus(HttpServletResponse.SC_OK);
                resp.setContentType(contentType(relative));
                try (OutputStream out = resp.getOutputStream()) {
                    Files.copy(realCandidate, out);
                }
                return true;
            }
        }
        if (relative.endsWith("/")) {
            return false;
        }
        String resourcePath = "static/" + relative;
        ClassLoader loader = StaticUiServlet.class.getClassLoader();
        URL url = loader.getResource(resourcePath);
        if (url == null) {
            return false;
        }
        // Avoid serving directory listings on file: classpath URLs.
        if ("file".equalsIgnoreCase(url.getProtocol())) {
            try {
                Path p = Path.of(url.toURI());
                if (Files.isDirectory(p)) {
                    return false;
                }
            } catch (Exception ignored) {
                return false;
            }
        }
        try (InputStream in = url.openStream()) {
            resp.setStatus(HttpServletResponse.SC_OK);
            resp.setContentType(contentType(relative));
            try (OutputStream out = resp.getOutputStream()) {
                in.transferTo(out);
            }
            return true;
        }
    }

    private static boolean hasExtension(String relative) {
        int slash = relative.lastIndexOf('/');
        int dot = relative.lastIndexOf('.');
        return dot > slash;
    }

    private static String contentType(String relative) {
        int dot = relative.lastIndexOf('.');
        if (dot >= 0) {
            String ext = relative.substring(dot).toLowerCase();
            String mapped = CONTENT_TYPES.get(ext);
            if (mapped != null) {
                return mapped;
            }
        }
        return "application/octet-stream";
    }
}
