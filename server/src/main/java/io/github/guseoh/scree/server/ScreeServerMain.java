package io.github.guseoh.scree.server;

import io.github.guseoh.scree.server.ScreeServer.ScreeServerConfig;
import io.github.guseoh.scree.server.control.TargetControlClient;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** CLI entry point for running the local standalone Scree web server (scree serve). */
public final class ScreeServerMain {
    private ScreeServerMain() {}

    public static void main(String[] args) throws Exception {
        String host = "127.0.0.1";
        int port = 19420;
        Path homeDir = Path.of(System.getProperty("user.home"), ".scree");
        String target = TargetControlClient.DEFAULT_CONTROL_BASE_URL;
        Path uiDir = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--host" -> host = requireValue(args, ++i, "--host");
                case "--port" -> port = Integer.parseInt(requireValue(args, ++i, "--port"));
                case "--home" -> homeDir = Path.of(requireValue(args, ++i, "--home"));
                case "--target" -> target = requireValue(args, ++i, "--target");
                case "--ui-dir" -> uiDir = Path.of(requireValue(args, ++i, "--ui-dir"));
                case "--help", "-h" -> {
                    printUsage();
                    return;
                }
                default -> {
                    System.err.println("Unknown option: " + arg);
                    printUsage();
                    System.exit(2);
                }
            }
        }

        if (!"127.0.0.1".equals(host) && !"localhost".equalsIgnoreCase(host) && !"::1".equals(host)) {
            System.err.println("[scree-server] WARNING: Binding to non-loopback host '" + host
                    + "' exposes local capture and target control endpoints to the network.");
        }

        ScreeServerConfig config = new ScreeServerConfig(
                host, port, homeDir, target, uiDir, Duration.ofMillis(300));
        CountDownLatch shutdown = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().unstarted(() -> {
            shutdown.countDown();
            try {
                closed.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }));
        try (ScreeServer server = ScreeServer.start(config)) {
            System.out.println("Scree Server listening at " + server.baseUrl());
            System.out.println("  WebSocket stream : " + server.wsBaseUrl() + "/ws/captures/{captureId}/live");
            System.out.println("  SQLite home      : " + homeDir.toAbsolutePath());
            System.out.println("  Target control   : " + server.targetClient().controlBaseUrl());
            shutdown.await();
        } finally {
            closed.countDown();
        }
    }

    private static String requireValue(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }

    private static void printUsage() {
        System.out.println("""
                Usage: scree serve [options]
                  --host <addr>    Bind address (default: 127.0.0.1)
                  --port <port>    HTTP/WS port (default: 19420)
                  --home <path>    Local Scree home directory (default: ~/.scree)
                  --target <url>   Target app control base URL (default: http://127.0.0.1:8080/internal/scree)
                  --ui-dir <path>  Optional directory containing built scree-ui static files
                  --help           Show this help message
                """);
    }
}
