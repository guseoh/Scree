package io.github.guseoh.scree.server;

import io.github.guseoh.scree.server.control.LiveCaptureManager;
import io.github.guseoh.scree.server.control.TargetControlClient;
import io.github.guseoh.scree.server.http.ScreeApiServlet;
import io.github.guseoh.scree.server.http.StaticUiServlet;
import io.github.guseoh.scree.server.store.CaptureStore;
import io.github.guseoh.scree.server.store.SqliteCaptureStore;
import io.github.guseoh.scree.server.stream.LiveCaptureWebSocketEndpoint;
import io.github.guseoh.scree.server.stream.LiveStreamHub;
import jakarta.servlet.ServletContext;
import jakarta.websocket.server.ServerContainer;
import jakarta.websocket.server.ServerEndpointConfig;
import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.websocket.server.WsSci;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/** Embedded Tomcat 11 + Jakarta WebSocket server hosting Scree REST API, WS Live Tick, and SPA UI. */
public final class ScreeServer implements AutoCloseable {
    private final ScreeServerConfig config;
    private final Tomcat tomcat;
    private final Path tomcatBaseDir;
    private final CaptureStore store;
    private final LiveStreamHub liveStreamHub;
    private final TargetControlClient targetClient;
    private final LiveCaptureManager liveCaptureManager;

    private ScreeServer(ScreeServerConfig config, Tomcat tomcat, Path tomcatBaseDir,
                        CaptureStore store, LiveStreamHub liveStreamHub,
                        TargetControlClient targetClient, LiveCaptureManager liveCaptureManager) {
        this.config = config;
        this.tomcat = tomcat;
        this.tomcatBaseDir = tomcatBaseDir;
        this.store = store;
        this.liveStreamHub = liveStreamHub;
        this.targetClient = targetClient;
        this.liveCaptureManager = liveCaptureManager;
    }

    public static ScreeServer start(ScreeServerConfig config) throws IOException {
        Objects.requireNonNull(config, "config");
        Path homeDir = config.homeDir().toAbsolutePath().normalize();
        Path dbPath = homeDir.resolve("scree.db");
        Path capturesDir = homeDir.resolve("captures");
        Files.createDirectories(capturesDir);

        SqliteCaptureStore store = new SqliteCaptureStore(dbPath);
        store.initialize();
        LiveStreamHub hub = new LiveStreamHub(store);
        TargetControlClient targetClient = new TargetControlClient(config.targetControlBaseUrl());
        LiveCaptureManager captureManager = new LiveCaptureManager(
                store, targetClient, hub, capturesDir, config.liveTickInterval());
        captureManager.discoverExistingCaptures();

        Path tomcatBase = Files.createTempDirectory("scree-tomcat-");
        Path docBase = tomcatBase.resolve("docbase");
        Files.createDirectories(docBase);

        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(tomcatBase.toString());
        Connector connector = new Connector("org.apache.coyote.http11.Http11NioProtocol");
        connector.setPort(config.port());
        connector.setProperty("address", config.host());
        tomcat.setConnector(connector);

        Context ctx = tomcat.addContext("", docBase.toString());
        ctx.addServletContainerInitializer(new WsSci(), Set.of());

        Tomcat.addServlet(ctx, "screeApi", new ScreeApiServlet(store, targetClient, captureManager));
        ctx.addServletMappingDecoded("/api/*", "screeApi");

        Tomcat.addServlet(ctx, "staticUi", new StaticUiServlet(config.uiDir()));
        ctx.addServletMappingDecoded("/", "staticUi");

        try {
            tomcat.start();
            ServletContext servletContext = ctx.getServletContext();
            ServerContainer serverContainer = (ServerContainer) servletContext.getAttribute(
                    "jakarta.websocket.server.ServerContainer");
            if (serverContainer == null) {
                throw new IllegalStateException("Jakarta WebSocket ServerContainer was not initialized");
            }
            ServerEndpointConfig endpointConfig = ServerEndpointConfig.Builder
                    .create(LiveCaptureWebSocketEndpoint.class, LiveCaptureWebSocketEndpoint.PATH)
                    .build();
            endpointConfig.getUserProperties().put(LiveCaptureWebSocketEndpoint.HUB_PROPERTY, hub);
            serverContainer.addEndpoint(endpointConfig);
        } catch (Exception e) {
            try {
                tomcat.stop();
                tomcat.destroy();
            } catch (LifecycleException suppressed) {
                e.addSuppressed(suppressed);
            }
            deleteRecursively(tomcatBase);
            captureManager.close();
            hub.close();
            store.close();
            throw new IOException("Failed to start ScreeServer", e);
        }

        return new ScreeServer(config, tomcat, tomcatBase, store, hub, targetClient, captureManager);
    }

    public int port() {
        return tomcat.getConnector().getLocalPort();
    }

    public String host() {
        return config.host();
    }

    public String baseUrl() {
        return "http://" + config.host() + ":" + port();
    }

    public String wsBaseUrl() {
        return "ws://" + config.host() + ":" + port();
    }

    public CaptureStore store() {
        return store;
    }

    public LiveStreamHub liveStreamHub() {
        return liveStreamHub;
    }

    public TargetControlClient targetClient() {
        return targetClient;
    }

    public LiveCaptureManager liveCaptureManager() {
        return liveCaptureManager;
    }

    @Override
    public void close() {
        liveCaptureManager.close();
        liveStreamHub.close();
        try {
            tomcat.stop();
            tomcat.destroy();
        } catch (LifecycleException ignored) {
            // Best-effort shutdown.
        }
        store.close();
        deleteRecursively(tomcatBaseDir);
    }

    private static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }

    public record ScreeServerConfig(
            String host,
            int port,
            Path homeDir,
            String targetControlBaseUrl,
            Path uiDir,
            Duration liveTickInterval
    ) {
        public static ScreeServerConfig defaults() {
            return new ScreeServerConfig(
                    "127.0.0.1",
                    19420,
                    Path.of(System.getProperty("user.home"), ".scree"),
                    TargetControlClient.DEFAULT_CONTROL_BASE_URL,
                    null,
                    Duration.ofMillis(300)
            );
        }
    }
}
