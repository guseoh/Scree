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
        CliCommand command;
        try {
            command = parseArgs(args);
        } catch (IllegalArgumentException invalid) {
            System.err.println(invalid.getMessage());
            printUsage();
            System.exit(2);
            return;
        }
        if (command.showHelp()) {
            printUsage();
            return;
        }
        if (command.showVersion()) {
            System.out.println("scree " + resolveVersion());
            return;
        }

        ScreeServerConfig config = command.config();
        String host = config.host();
        if (!"127.0.0.1".equals(host) && !"localhost".equalsIgnoreCase(host) && !"::1".equals(host)) {
            System.err.println("[scree-server] WARNING: Binding to non-loopback host '" + host
                    + "' exposes local capture and target control endpoints to the network.");
        }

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
            System.out.println("  SQLite home      : " + config.homeDir().toAbsolutePath());
            System.out.println("  Target control   : " + server.targetClient().controlBaseUrl());
            shutdown.await();
        } finally {
            closed.countDown();
        }
    }

    static CliCommand parseArgs(String[] args) {
        String host = "127.0.0.1";
        int port = 19420;
        Path homeDir = Path.of(System.getProperty("user.home"), ".scree");
        String target = TargetControlClient.DEFAULT_CONTROL_BASE_URL;
        Path uiDir = null;

        int startIndex = 0;
        if (args.length > 0 && "serve".equals(args[0])) {
            startIndex = 1;
        }

        for (int i = startIndex; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--host" -> host = requireValue(args, ++i, "--host");
                case "--port" -> {
                    String rawPort = requireValue(args, ++i, "--port");
                    try {
                        port = Integer.parseInt(rawPort);
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("Invalid integer for --port: " + rawPort, e);
                    }
                    if (port < 0 || port > 65535) {
                        throw new IllegalArgumentException("Port out of range (0-65535): " + port);
                    }
                }
                case "--home" -> homeDir = Path.of(requireValue(args, ++i, "--home"));
                case "--target" -> target = requireValue(args, ++i, "--target");
                case "--ui-dir" -> uiDir = Path.of(requireValue(args, ++i, "--ui-dir"));
                case "--version", "-v" -> {
                    return new CliCommand(false, true, null);
                }
                case "--help", "-h" -> {
                    return new CliCommand(true, false, null);
                }
                default -> throw new IllegalArgumentException("Unknown option: " + arg);
            }
        }

        ScreeServerConfig config = new ScreeServerConfig(
                host, port, homeDir, target, uiDir, Duration.ofMillis(300));
        return new CliCommand(false, false, config);
    }

    private static String resolveVersion() {
        String impl = ScreeServerMain.class.getPackage().getImplementationVersion();
        return (impl == null || impl.isBlank()) ? "0.1.0-SNAPSHOT" : impl;
    }

    private static String requireValue(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }

    private static void printUsage() {
        System.out.println("""
                Usage: scree [serve] [options]
                  --host <addr>    Bind address (default: 127.0.0.1)
                  --port <port>    HTTP/WS port (default: 19420)
                  --home <path>    Local Scree home directory (default: ~/.scree)
                  --target <url>   Target app control base URL (default: http://127.0.0.1:8080/internal/scree)
                  --ui-dir <path>  Optional directory containing built scree-ui static files
                  --version, -v    Show Scree version
                  --help, -h       Show this help message
                """);
    }

    record CliCommand(boolean showHelp, boolean showVersion, ScreeServerConfig config) {}
}
