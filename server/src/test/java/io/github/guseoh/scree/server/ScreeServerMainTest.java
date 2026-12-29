package io.github.guseoh.scree.server;

import io.github.guseoh.scree.server.control.DemoCaptureSeeder;
import io.github.guseoh.scree.server.store.SqliteCaptureStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ScreeServerMainTest {

    @Test
    void parsesOptionalServeSubcommandAndFlags() {
        var cmd = ScreeServerMain.parseArgs(new String[]{
                "serve", "--host", "localhost", "--port", "19500",
                "--home", "/tmp/scree-home", "--target", "http://127.0.0.1:9090/internal/scree"
        });
        assertFalse(cmd.showHelp());
        assertFalse(cmd.showVersion());
        assertEquals("localhost", cmd.config().host());
        assertEquals(19500, cmd.config().port());
        assertEquals(Path.of("/tmp/scree-home"), cmd.config().homeDir());
        assertEquals("http://127.0.0.1:9090/internal/scree", cmd.config().targetControlBaseUrl());

        var bare = ScreeServerMain.parseArgs(new String[]{"--port", "0"});
        assertEquals("127.0.0.1", bare.config().host());
        assertEquals(0, bare.config().port());
    }

    @Test
    void handlesHelpVersionAndRejectsInvalidArguments() {
        assertTrue(ScreeServerMain.parseArgs(new String[]{"serve", "--help"}).showHelp());
        assertTrue(ScreeServerMain.parseArgs(new String[]{"--version"}).showVersion());

        assertThrows(IllegalArgumentException.class,
                () -> ScreeServerMain.parseArgs(new String[]{"--port", "99999"}));
        assertThrows(IllegalArgumentException.class,
                () -> ScreeServerMain.parseArgs(new String[]{"--port", "abc"}));
        assertThrows(IllegalArgumentException.class,
                () -> ScreeServerMain.parseArgs(new String[]{"--unknown"}));
        assertThrows(IllegalArgumentException.class,
                () -> ScreeServerMain.parseArgs(new String[]{"analyze"}));
        assertThrows(IllegalArgumentException.class,
                () -> ScreeServerMain.parseArgs(new String[]{"compare", "only-one.jsonl"}));
    }

    @Test
    void runtimeAcceptsExistingCaptureWithoutRecording(@TempDir Path temp) throws Exception {
        try (var store = new SqliteCaptureStore(temp.resolve("runtime.db"))) {
            store.initialize();
            DemoCaptureSeeder.seed(temp, store);
        }
        var buf = new ByteArrayOutputStream();
        String path = temp.resolve(DemoCaptureSeeder.BEFORE_ID).resolve("events.jsonl").toString();
        assertEquals(0, ScreeServerMain.executeCli(new String[]{"runtime", path}, new PrintStream(buf), System.err));
        assertTrue(buf.toString().contains("nextCalls"));
        assertTrue(buf.toString().contains("matchedRecording"));
    }

    @Test
    void checksK6SummaryAndRouteBudgets(@TempDir Path temp) throws Exception {
        try (var store = new SqliteCaptureStore(temp.resolve("load.db"))) {
            store.initialize();
            DemoCaptureSeeder.seed(temp, store);
        }
        Files.writeString(temp.resolve("k6.json"), """
                {"metrics":{"http_reqs":{"values":{"count":6}},"http_req_duration":{"values":{"p(95)":91}}}}
                """);
        var path = temp.resolve("config.json");
        String config = """
                {"route":"POST /api/orders/checkout",
                 "base":[{"events":"%s/events.jsonl","summary":"k6.json"}],
                 "target":[{"events":"%s/events.jsonl","summary":"k6.json"}],
                 "maxHttpP95Ms":90}
                """.formatted(DemoCaptureSeeder.BEFORE_ID, DemoCaptureSeeder.AFTER_ID);
        Files.writeString(path, config);
        String[] args = {"load-check", path.toString()};
        var buf = new ByteArrayOutputStream();
        assertEquals(1, ScreeServerMain.executeCli(args, new PrintStream(buf), System.err));
        assertTrue(buf.toString().contains("httpP95Ms median"));
        Files.writeString(path, config.replace(":90", ":100"));
        assertEquals(0, ScreeServerMain.executeCli(args, new PrintStream(buf), System.err));
        Files.writeString(temp.resolve("k6.json"), "{}");
        assertEquals(2, ScreeServerMain.executeCli(args, new PrintStream(buf), new PrintStream(buf)));
        assertEquals(5.0, LoadCheck.range(java.util.List.of(7.0, 1.0, 3.0, 9.0)).median());
    }

    @Test
    void executesAnalyzeCompareAndCheckSubcommands(@TempDir Path tempDir) throws Exception {
        Path capturesDir = tempDir.resolve("captures");
        try (SqliteCaptureStore store = new SqliteCaptureStore(tempDir.resolve("scree.db"))) {
            store.initialize();
            DemoCaptureSeeder.seed(capturesDir, store);
        }
        Path beforeFile = capturesDir.resolve(DemoCaptureSeeder.BEFORE_ID).resolve("events.jsonl");
        Path afterFile = capturesDir.resolve(DemoCaptureSeeder.AFTER_ID).resolve("events.jsonl");
        Path mdOut = tempDir.resolve("report.md");

        // 1. analyze --format md --output
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int analyzeCode = ScreeServerMain.executeCli(
                new String[]{"analyze", beforeFile.toString(), "--format", "md", "--output", mdOut.toString()},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));
        assertEquals(0, analyzeCode);
        String md = Files.readString(mdOut, StandardCharsets.UTF_8);
        assertTrue(md.contains("# Scree Connection Pool Analysis"));
        assertTrue(md.contains("EXTERNAL_IO_OBSERVED"));
        assertTrue(md.contains("Root Blockers"));

        // 2. compare --format md
        outBuf.reset();
        int cmpCode = ScreeServerMain.executeCli(
                new String[]{"compare", beforeFile.toString(), afterFile.toString(), "--format", "md"},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));
        assertEquals(0, cmpCode);
        String cmpOut = outBuf.toString(StandardCharsets.UTF_8);
        assertTrue(cmpOut.contains("# Scree Before-After Comparison"));
        assertTrue(cmpOut.contains("P95 Acquire Wait"));

        // 3. check: Before fails strict CI gate (exit 1), After passes (exit 0)
        outBuf.reset();
        int failCode = ScreeServerMain.executeCli(
                new String[]{"check", beforeFile.toString(), "--max-failed-acquires", "0", "--max-n-plus-one", "0", "--require-complete"},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));
        assertEquals(1, failCode);
        assertTrue(outBuf.toString(StandardCharsets.UTF_8).contains("FAIL"));

        outBuf.reset();
        int passCode = ScreeServerMain.executeCli(
                new String[]{"check", afterFile.toString(), "--max-p95-wait-ms", "10", "--max-failed-acquires", "0",
                        "--max-n-plus-one", "0", "--max-osiv", "0", "--max-lock-waits", "0", "--require-complete"},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));
        assertEquals(0, passCode);
        assertTrue(outBuf.toString(StandardCharsets.UTF_8).contains("PASS"));

        var usage = ScreeServerMain.parseArgs(new String[]{"check", afterFile.toString(),
                "--max-repeated-acquire-requests", "3", "--max-concurrent-lease-requests", "1",
                "--max-external-io-in-tx", "2"}).check().thresholds();
        assertEquals(3L, usage.maxRepeatedAcquireRequests());
        assertEquals(1L, usage.maxConcurrentLeaseRequests());
        assertEquals(2L, usage.maxExternalIoInTxCalls());
    }
}
