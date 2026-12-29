package io.github.guseoh.scree.server;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.CiGateEvaluator;
import io.github.guseoh.scree.analyzer.CompareEngine;
import io.github.guseoh.scree.analyzer.MarkdownReportExporter;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.CompareReport;
import io.github.guseoh.scree.server.ScreeServer.ScreeServerConfig;
import io.github.guseoh.scree.server.control.TargetControlClient;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * CLI entry point for Scree:
 * - {@code scree [serve] [options]} — starts the standalone local web server
 * - {@code scree analyze <events.jsonl> [--format text|json|md] [--output <path>]}
 * - {@code scree compare <base.jsonl> <target.jsonl> [--format text|json|md] [--output <path>]}
 * - {@code scree check <events.jsonl> [--max-p95-wait-ms N] ... [--require-complete]}
 */
public final class ScreeServerMain {
    private static final JsonMapper JSON = new JsonMapper();

    private ScreeServerMain() {}

    public static void main(String[] args) throws Exception {
        int code = executeCli(args, System.out, System.err);
        if (code != 0) {
            System.exit(code);
        }
    }

    static int executeCli(String[] args, PrintStream out, PrintStream err) throws Exception {
        CliCommand command;
        try {
            if (args.length > 0 && "runtime".equals(args[0])) {
                if (args.length < 2 || args.length > 3) throw new IllegalArgumentException("Expected runtime events.jsonl [recording.jfr]");
                var report = io.github.guseoh.scree.analyzer.RuntimeEvidence.analyze(
                        Path.of(args[1]), args.length == 3 ? Path.of(args[2]) : null);
                out.println(new tools.jackson.databind.json.JsonMapper().writerWithDefaultPrettyPrinter().writeValueAsString(report));
                return 0;
            }
            if (args.length > 0 && "load-check".equals(args[0])) {
                if (args.length != 2) throw new IllegalArgumentException("Expected load-check config.json");
                return LoadCheck.run(Path.of(args[1]), out);
            }
            if (args.length > 0 && "patterns".equals(args[0])) {
                var runs = new java.util.TreeMap<Integer, AnalyzedCapture>();
                for (int i = 1; i < args.length; i++) {
                    String[] parts = args[i].split("=", 2);
                    if (parts.length != 2) throw new IllegalArgumentException("Expected items=events.jsonl");
                    int items = Integer.parseInt(parts[0]);
                    if (items < 1 || runs.containsKey(items)) throw new IllegalArgumentException("Invalid or duplicate size");
                    runs.put(items, CaptureAnalyzer.analyzeFile(Path.of(parts[1])));
                }
                var patterns = io.github.guseoh.scree.analyzer.QueryPatterns.compare(runs);
                out.println(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(patterns));
                return 0;
            }
            command = parseArgs(args);
        } catch (IllegalArgumentException invalid) {
            err.println(invalid.getMessage());
            printUsage(out);
            return 2;
        }
        if (command.showHelp()) {
            printUsage(out);
            return 0;
        }
        if (command.showVersion()) {
            out.println("scree " + resolveVersion());
            return 0;
        }

        return switch (command.mode()) {
            case SERVE -> runServe(command.config(), out, err);
            case ANALYZE -> runAnalyze(command.analyze(), out);
            case COMPARE -> runCompare(command.compare(), out);
            case CHECK -> runCheck(command.check(), out);
            default -> 0;
        };
    }

    private static int runServe(ScreeServerConfig config, PrintStream out, PrintStream err) throws Exception {
        String host = config.host();
        if (!"127.0.0.1".equals(host) && !"localhost".equalsIgnoreCase(host) && !"::1".equals(host)) {
            err.println("[scree-server] WARNING: Binding to non-loopback host '" + host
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
            out.println("Scree Server listening at " + server.baseUrl());
            out.println("  WebSocket stream : " + server.wsBaseUrl() + "/ws/captures/{captureId}/live");
            out.println("  SQLite home      : " + config.homeDir().toAbsolutePath());
            out.println("  Target control   : " + server.targetClient().controlBaseUrl());
            shutdown.await();
        } finally {
            closed.countDown();
        }
        return 0;
    }

    private static int runAnalyze(AnalyzeOptions opts, PrintStream out) throws IOException {
        if (!Files.isRegularFile(opts.eventsPath())) {
            throw new IllegalArgumentException("Capture file not found: " + opts.eventsPath());
        }
        AnalyzedCapture analyzed = CaptureAnalyzer.analyzeFile(opts.eventsPath());
        String rendered = switch (opts.format()) {
            case "json" -> JSON.writerWithDefaultPrettyPrinter().writeValueAsString(analyzed.overview());
            case "md", "markdown" -> MarkdownReportExporter.exportCapture(analyzed);
            default -> MarkdownReportExporter.exportTextSummary(analyzed);
        };
        writeOrPrint(rendered, opts.outputPath(), out);
        return 0;
    }

    private static int runCompare(CompareOptions opts, PrintStream out) throws IOException {
        if (!Files.isRegularFile(opts.basePath())) {
            throw new IllegalArgumentException("Base capture file not found: " + opts.basePath());
        }
        if (!Files.isRegularFile(opts.targetPath())) {
            throw new IllegalArgumentException("Target capture file not found: " + opts.targetPath());
        }
        AnalyzedCapture base = CaptureAnalyzer.analyzeFile(opts.basePath());
        AnalyzedCapture target = CaptureAnalyzer.analyzeFile(opts.targetPath());
        CompareReport report = CompareEngine.compare(base, target);
        String rendered = switch (opts.format()) {
            case "json" -> JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report);
            case "md", "markdown" -> MarkdownReportExporter.exportCompare(report);
            default -> MarkdownReportExporter.exportTextCompare(report);
        };
        writeOrPrint(rendered, opts.outputPath(), out);
        return 0;
    }

    private static int runCheck(CheckOptions opts, PrintStream out) throws IOException {
        if (!Files.isRegularFile(opts.eventsPath())) {
            throw new IllegalArgumentException("Capture file not found: " + opts.eventsPath());
        }
        AnalyzedCapture analyzed = CaptureAnalyzer.analyzeFile(opts.eventsPath());
        CiGateEvaluator.GateResult result = CiGateEvaluator.evaluate(analyzed, opts.thresholds());
        if ("json".equals(opts.format())) {
            out.println(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        } else {
            out.println((result.passed() ? "PASS" : "FAIL") + " — " + result.label()
                    + " (" + result.captureId() + ", " + result.completeness() + ")");
            for (CiGateEvaluator.Violation v : result.violations()) {
                out.println("  [x] " + v.message());
            }
        }
        return result.passed() ? 0 : 1;
    }

    private static void writeOrPrint(String content, Path outputPath, PrintStream out) throws IOException {
        if (outputPath != null) {
            Path abs = outputPath.toAbsolutePath();
            if (abs.getParent() != null) {
                Files.createDirectories(abs.getParent());
            }
            Files.writeString(abs, content, StandardCharsets.UTF_8);
            out.println("Wrote report to " + abs);
        } else {
            out.print(content);
            if (!content.endsWith("\n")) {
                out.println();
            }
        }
    }

    static CliCommand parseArgs(String[] args) {
        if (args.length > 0) {
            switch (args[0]) {
                case "analyze" -> {
                    return parseAnalyzeArgs(args);
                }
                case "compare" -> {
                    return parseCompareArgs(args);
                }
                case "check" -> {
                    return parseCheckArgs(args);
                }
                case "--help", "-h", "help" -> {
                    return CliCommand.help();
                }
                case "--version", "-v" -> {
                    return CliCommand.version();
                }
                default -> {}
            }
        }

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
                    return CliCommand.version();
                }
                case "--help", "-h" -> {
                    return CliCommand.help();
                }
                default -> throw new IllegalArgumentException("Unknown option: " + arg);
            }
        }

        ScreeServerConfig config = new ScreeServerConfig(
                host, port, homeDir, target, uiDir, Duration.ofMillis(300));
        return CliCommand.serve(config);
    }

    private static CliCommand parseAnalyzeArgs(String[] args) {
        Path eventsPath = null;
        String format = "text";
        Path output = null;
        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--help", "-h" -> {
                    return CliCommand.help();
                }
                case "--format", "-f" -> format = validateFormat(requireValue(args, ++i, arg), true);
                case "--output", "-o" -> output = Path.of(requireValue(args, ++i, arg));
                default -> {
                    if (arg.startsWith("-")) {
                        throw new IllegalArgumentException("Unknown option for analyze: " + arg);
                    }
                    if (eventsPath != null) {
                        throw new IllegalArgumentException("Unexpected extra argument for analyze: " + arg);
                    }
                    eventsPath = Path.of(arg);
                }
            }
        }
        if (eventsPath == null) {
            throw new IllegalArgumentException("Missing required <events.jsonl> argument for analyze");
        }
        return new CliCommand(Mode.ANALYZE, false, false, null, new AnalyzeOptions(eventsPath, format, output), null, null);
    }

    private static CliCommand parseCompareArgs(String[] args) {
        Path basePath = null;
        Path targetPath = null;
        String format = "text";
        Path output = null;
        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--help", "-h" -> {
                    return CliCommand.help();
                }
                case "--format", "-f" -> format = validateFormat(requireValue(args, ++i, arg), true);
                case "--output", "-o" -> output = Path.of(requireValue(args, ++i, arg));
                default -> {
                    if (arg.startsWith("-")) {
                        throw new IllegalArgumentException("Unknown option for compare: " + arg);
                    }
                    if (basePath == null) {
                        basePath = Path.of(arg);
                    } else if (targetPath == null) {
                        targetPath = Path.of(arg);
                    } else {
                        throw new IllegalArgumentException("Unexpected extra argument for compare: " + arg);
                    }
                }
            }
        }
        if (basePath == null || targetPath == null) {
            throw new IllegalArgumentException("compare requires <base.jsonl> <target.jsonl>");
        }
        return new CliCommand(Mode.COMPARE, false, false, null, null,
                new CompareOptions(basePath, targetPath, format, output), null);
    }

    private static CliCommand parseCheckArgs(String[] args) {
        Path eventsPath = null;
        Double maxP95WaitMs = null;
        Double maxP95HoldMs = null;
        Long maxFailed = null;
        Long maxNPlusOne = null;
        Long maxOsiv = null;
        Long maxLocks = null;
        Long maxNPlusOneRequests = null;
        Long maxPostTxIdle = null;
        Long maxRepeatedAcquire = null;
        Long maxConcurrentLeases = null;
        Long maxExternalIoInTx = null;
        boolean requireComplete = false;
        String format = "text";

        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--help", "-h" -> {
                    return CliCommand.help();
                }
                case "--max-p95-wait-ms" -> maxP95WaitMs = parseNonNegativeDouble(requireValue(args, ++i, arg), arg);
                case "--max-p95-hold-ms" -> maxP95HoldMs = parseNonNegativeDouble(requireValue(args, ++i, arg), arg);
                case "--max-failed-acquires" -> maxFailed = parseNonNegativeLong(requireValue(args, ++i, arg), arg);
                case "--max-n-plus-one" -> maxNPlusOne = parseNonNegativeLong(requireValue(args, ++i, arg), arg);
                case "--max-n-plus-one-requests" ->
                        maxNPlusOneRequests = parseNonNegativeLong(requireValue(args, ++i, arg), arg);
                case "--max-post-tx-idle" -> maxPostTxIdle = parseNonNegativeLong(requireValue(args, ++i, arg), arg);
                case "--max-repeated-acquire-requests" ->
                        maxRepeatedAcquire = parseNonNegativeLong(requireValue(args, ++i, arg), arg);
                case "--max-concurrent-lease-requests" ->
                        maxConcurrentLeases = parseNonNegativeLong(requireValue(args, ++i, arg), arg);
                case "--max-external-io-in-tx" ->
                        maxExternalIoInTx = parseNonNegativeLong(requireValue(args, ++i, arg), arg);
                case "--max-osiv" -> maxOsiv = parseNonNegativeLong(requireValue(args, ++i, arg), arg);
                case "--max-lock-waits" -> maxLocks = parseNonNegativeLong(requireValue(args, ++i, arg), arg);
                case "--require-complete" -> requireComplete = true;
                case "--format", "-f" -> format = validateFormat(requireValue(args, ++i, arg), false);
                default -> {
                    if (arg.startsWith("-")) {
                        throw new IllegalArgumentException("Unknown option for check: " + arg);
                    }
                    if (eventsPath != null) {
                        throw new IllegalArgumentException("Unexpected extra argument for check: " + arg);
                    }
                    eventsPath = Path.of(arg);
                }
            }
        }
        if (eventsPath == null) {
            throw new IllegalArgumentException("Missing required <events.jsonl> argument for check");
        }
        var thresholds = new CiGateEvaluator.Thresholds(
                maxP95WaitMs, maxP95HoldMs, maxFailed, maxNPlusOne, maxOsiv, maxLocks, requireComplete,
                maxNPlusOneRequests, maxPostTxIdle, maxRepeatedAcquire, maxConcurrentLeases, maxExternalIoInTx);
        return new CliCommand(Mode.CHECK, false, false, null, null, null,
                new CheckOptions(eventsPath, thresholds, format));
    }

    private static String validateFormat(String raw, boolean allowMd) {
        String lower = raw.toLowerCase();
        if ("text".equals(lower) || "json".equals(lower)) {
            return lower;
        }
        if (allowMd && ("md".equals(lower) || "markdown".equals(lower))) {
            return "md";
        }
        throw new IllegalArgumentException("Unsupported --format: " + raw + " (expected text, json"
                + (allowMd ? ", md" : "") + ")");
    }

    private static double parseNonNegativeDouble(String raw, String flag) {
        try {
            double v = Double.parseDouble(raw);
            if (!Double.isFinite(v) || v < 0) {
                throw new IllegalArgumentException(flag + " must be >= 0: " + raw);
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid number for " + flag + ": " + raw, e);
        }
    }

    private static long parseNonNegativeLong(String raw, String flag) {
        try {
            long v = Long.parseLong(raw);
            if (v < 0) {
                throw new IllegalArgumentException(flag + " must be >= 0: " + raw);
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + flag + ": " + raw, e);
        }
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

    private static void printUsage(PrintStream out) {
        out.println("""
                Usage:
                  scree [serve] [options]
                    --host <addr>       Bind address (default: 127.0.0.1)
                    --port <port>       HTTP/WS port (default: 19420)
                    --home <path>       Local Scree home directory (default: ~/.scree)
                    --target <url>      Target app control base URL (default: http://127.0.0.1:8080/internal/scree)
                    --ui-dir <path>     Optional directory containing built scree-ui static files

                  scree analyze <events.jsonl> [--format text|json|md] [--output <file>]
                  scree compare <base.jsonl> <target.jsonl> [--format text|json|md] [--output <file>]
                  scree runtime <events.jsonl> [recording.jfr]
                  scree load-check config.json
                    Compare repeated k6 summaries with route SQL and acquisition budgets.

                  scree patterns 1=small.jsonl 5=medium.jsonl 20=large.jsonl
                    Compare SQL calls per request for at least three fixture sizes.

                  scree check <events.jsonl> [thresholds...] [--format text|json]
                    --max-p95-wait-ms <ms>      Fail if P95 acquire wait exceeds threshold
                    --max-p95-hold-ms <ms>      Fail if P95 lease duration exceeds threshold
                    --max-failed-acquires <n>   Fail if failed acquire attempts exceed n
                    --max-n-plus-one <n>        Fail if N+1 suspected leases exceed n
                    --max-n-plus-one-requests <n>  Fail if N+1 suspected requests (across leases) exceed n
                    --max-osiv <n>              Fail if leases running SQL after their transaction exceed n
                    --max-post-tx-idle <n>      Fail if leases held idle after their transaction exceed n
                    --max-repeated-acquire-requests <n>  Fail if requests borrowing 5 or more connections exceed n
                    --max-concurrent-lease-requests <n>  Fail if requests holding 2 or more connections at once exceed n
                    --max-external-io-in-tx <n>  Fail if external calls inside a transaction exceed n
                    --max-lock-waits <n>        Fail if lock wait observations exceed n
                    --require-complete          Require COMPLETE and evidence for requested checks

                  --version, -v         Show Scree version
                  --help, -h            Show this help message
                """);
    }

    enum Mode { SERVE, ANALYZE, COMPARE, CHECK, HELP, VERSION }

    record AnalyzeOptions(Path eventsPath, String format, Path outputPath) {}

    record CompareOptions(Path basePath, Path targetPath, String format, Path outputPath) {}

    record CheckOptions(Path eventsPath, CiGateEvaluator.Thresholds thresholds, String format) {}

    record CliCommand(
            Mode mode,
            boolean showHelp,
            boolean showVersion,
            ScreeServerConfig config,
            AnalyzeOptions analyze,
            CompareOptions compare,
            CheckOptions check
    ) {
        static CliCommand help() {
            return new CliCommand(Mode.HELP, true, false, null, null, null, null);
        }

        static CliCommand version() {
            return new CliCommand(Mode.VERSION, false, true, null, null, null, null);
        }

        static CliCommand serve(ScreeServerConfig config) {
            return new CliCommand(Mode.SERVE, false, false, config, null, null, null);
        }
    }
}
