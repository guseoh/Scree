package io.github.guseoh.scree.starter;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.CompareEngine;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;
import io.github.guseoh.scree.analyzer.model.CompareReport;
import io.github.guseoh.scree.capture.CaptureController;
import io.github.guseoh.scree.capture.InstrumentedDataSource;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import io.github.guseoh.scree.starter.osiv.OsivTestApplication;
import io.github.guseoh.scree.starter.osiv.TestOrder;
import io.github.guseoh.scree.starter.osiv.TestOrderItem;
import io.github.guseoh.scree.starter.osiv.TestOrderRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 6 reproducible self-overhead benchmark and 4 controlled bottleneck Before-After experiments.
 */
class ScreeOverheadBenchmarkTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = new JsonMapper();

    @TempDir Path temp;

    @Test
    void measuresScreeObserverOverheadBaselineVsIdleVsCapturing() throws Exception {
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("scree-bench-pool");
        cfg.setJdbcUrl("jdbc:h2:mem:scree_bench_" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        cfg.setUsername("sa");
        cfg.setPassword("");
        cfg.setMaximumPoolSize(4);

        try (HikariDataSource pool = new HikariDataSource(cfg);
             CaptureController controller = new CaptureController(
                     temp.resolve("bench-caps"), "bench-app", pool.getPoolName(),
                     pool.getMaximumPoolSize(), CaptureController.PoolMetricsSupplier.NONE)) {
            InstrumentedDataSource instrumented = new InstrumentedDataSource(pool, pool.getPoolName(), controller);

            // Warm up all 3 code paths (Baseline, IDLE, CAPTURING) before timing so C2 JIT
            // compilation finishes evenly and does not bias whichever mode runs first.
            int warmupPerMode = 1_500;
            runSelectSamples(pool, warmupPerMode);
            runSelectSamples(instrumented, warmupPerMode);
            controller.start(new CaptureController.StartRequest(
                    "overhead-warmup", List.of("warmup"), null, 32_768, SqlFingerprintMode.NORMALIZED, null));
            runSelectSamples(instrumented, warmupPerMode);
            CaptureController.StopResult warmupStopped = controller.stop();
            assertEquals("COMPLETE", warmupStopped.completeness(), "Warmup capture must drain cleanly");

            // Interleave 5 rounds x 500 ops per mode (2,500 measured ops/mode) to eliminate ordering drift.
            int rounds = 5;
            int opsPerRound = 500;
            int totalMeasured = rounds * opsPerRound;
            long[] baselineSamples = new long[totalMeasured];
            long[] idleSamples = new long[totalMeasured];
            long[] capturingSamples = new long[totalMeasured];
            long baselineWall = 0L;
            long idleWall = 0L;
            long capturingWall = 0L;

            for (int r = 0; r < rounds; r++) {
                int offset = r * opsPerRound;
                if (r % 2 == 0) {
                    baselineWall += recordRound(pool, baselineSamples, offset, opsPerRound);
                    idleWall += recordRound(instrumented, idleSamples, offset, opsPerRound);
                } else {
                    idleWall += recordRound(instrumented, idleSamples, offset, opsPerRound);
                    baselineWall += recordRound(pool, baselineSamples, offset, opsPerRound);
                }
                CaptureController.StartResult started = controller.start(new CaptureController.StartRequest(
                        "overhead-bench-r" + r, List.of("phase6"), null, 32_768, SqlFingerprintMode.NORMALIZED, null));
                capturingWall += recordRound(instrumented, capturingSamples, offset, opsPerRound);
                CaptureController.StopResult stopped = controller.stop();

                assertEquals("COMPLETE", stopped.completeness(), "Benchmark capture must drain completely");
                assertEquals(0L, stopped.summary().dropped(), "Benchmark capture must not drop events");
                assertEquals(0L, stopped.summary().openLeases());
                if (r == rounds - 1) {
                    AnalyzedCapture analyzed = CaptureAnalyzer.analyzeFile(Path.of(started.eventsPath()));
                    assertEquals(opsPerRound, analyzed.leases().size());
                }
            }

            BenchStats baseline = computeStats(baselineSamples, baselineWall);
            BenchStats idle = computeStats(idleSamples, idleWall);
            BenchStats capturing = computeStats(capturingSamples, capturingWall);

            System.out.printf(Locale.ROOT,
                    "%n=== PHASE 6 SELF-OVERHEAD BENCHMARK (HikariCP + H2, interleaved %dx%d=%d ops/mode) ===%n"
                            + "| Mode | P50 (us) | P95 (us) | P99 (us) | Mean (us) | Throughput (ops/s) |%n"
                            + "| --- | ---: | ---: | ---: | ---: | ---: |%n"
                            + "| Baseline (Raw Hikari) | %.1f | %.1f | %.1f | %.1f | %.0f |%n"
                            + "| Scree IDLE | %.1f | %.1f | %.1f | %.1f | %.0f |%n"
                            + "| Scree CAPTURING (NORMALIZED) | %.1f | %.1f | %.1f | %.1f | %.0f |%n",
                    rounds, opsPerRound, totalMeasured,
                    baseline.p50Us, baseline.p95Us, baseline.p99Us, baseline.meanUs, baseline.opsPerSec,
                    idle.p50Us, idle.p95Us, idle.p99Us, idle.meanUs, idle.opsPerSec,
                    capturing.p50Us, capturing.p95Us, capturing.p99Us, capturing.meanUs, capturing.opsPerSec);
        }
    }

    @Test
    void runsControlledBottleneckBeforeAfterExperiments() throws Exception {
        // Exp 1: External I/O Inside vs Outside @Transactional (pool=2, 4 concurrent requests, 60ms delay)
        String db1 = "exp1_" + System.nanoTime();
        CompareReport exp1;
        try (ConfigurableApplicationContext app = startApp(temp.resolve("exp1"), db1, false, 2)) {
            seedOrders(app, 2);
            get(app, "/orders/1/io-out-tx?delayMs=0"); // warm up

            Path before1 = startCapture(app, "exp1-io-in-tx");
            runConcurrentGets(app, "/orders/1/io-in-tx?delayMs=60", 4);
            JsonNode stop1Before = stopCapture(app);
            assertEquals("COMPLETE", stop1Before.path("completeness").asString(), stop1Before.toString());

            Path after1 = startCapture(app, "exp1-io-out-tx");
            runConcurrentGets(app, "/orders/1/io-out-tx?delayMs=60", 4);
            JsonNode stop1After = stopCapture(app);
            assertEquals("COMPLETE", stop1After.path("completeness").asString(), stop1After.toString());

            exp1 = CompareEngine.compare(CaptureAnalyzer.analyzeFile(before1), CaptureAnalyzer.analyzeFile(after1));
            double resBefore = attributionMs(exp1, AttributionCategory.NON_JDBC_RESIDUAL, true);
            double resAfter = attributionMs(exp1, AttributionCategory.NON_JDBC_RESIDUAL, false);
            assertTrue(resAfter < resBefore, "NON_JDBC_RESIDUAL must drop when external I/O moves outside @Transactional");
            assertTrue(exp1.kpiDiff().p95LeaseDurationMs().delta() < 0,
                    "P95 lease duration must drop when external I/O leaves @Transactional");
        }

        // Exp 2: N+1 Queries vs JOIN FETCH (8 orders -> 9 queries vs 1 query)
        String db2 = "exp2_" + System.nanoTime();
        CompareReport exp2;
        try (ConfigurableApplicationContext app = startApp(temp.resolve("exp2"), db2, false, 2)) {
            seedOrders(app, 8);
            get(app, "/orders/fetch-join-all"); // warm up

            Path before2 = startCapture(app, "exp2-n-plus-one");
            assertEquals(200, get(app, "/orders/n-plus-one").statusCode());
            assertEquals("COMPLETE", stopCapture(app).path("completeness").asString());

            Path after2 = startCapture(app, "exp2-fetch-join");
            assertEquals(200, get(app, "/orders/fetch-join-all").statusCode());
            assertEquals("COMPLETE", stopCapture(app).path("completeness").asString());

            exp2 = CompareEngine.compare(CaptureAnalyzer.analyzeFile(before2, 5), CaptureAnalyzer.analyzeFile(after2, 5));
            assertTrue(exp2.kpiDiff().nPlusOneSuspectedLeases().base() >= 1);
            assertEquals(0L, exp2.kpiDiff().nPlusOneSuspectedLeases().target());
            assertTrue(exp2.sqlDiffs().stream()
                    .anyMatch(d -> d.status() == CompareReport.SqlDiffStatus.REMOVED_IN_TARGET
                            && d.baseCount() >= 8),
                    "Repeated lazy item SELECT must be marked REMOVED_IN_TARGET");
        }

        // Exp 3: OSIV ON vs OSIV OFF + Fetch Join
        String db3 = "exp3_" + System.nanoTime();
        Path before3;
        try (ConfigurableApplicationContext appOn = startApp(temp.resolve("exp3-on"), db3, true, 2)) {
            seedOrders(appOn, 2);
            get(appOn, "/orders/1/osiv-lazy?delayMs=0"); // warm up
            before3 = startCapture(appOn, "exp3-osiv-on");
            assertEquals(200, get(appOn, "/orders/1/osiv-lazy?delayMs=45").statusCode());
            assertEquals("COMPLETE", stopCapture(appOn).path("completeness").asString());
        }
        Path after3;
        try (ConfigurableApplicationContext appOff = startApp(temp.resolve("exp3-off"), db3 + "_off", false, 2)) {
            seedOrders(appOff, 2);
            get(appOff, "/orders/1/fetch-join?delayMs=0"); // warm up
            after3 = startCapture(appOff, "exp3-osiv-off");
            assertEquals(200, get(appOff, "/orders/1/fetch-join?delayMs=45").statusCode());
            assertEquals("COMPLETE", stopCapture(appOff).path("completeness").asString());
        }
        CompareReport exp3 = CompareEngine.compare(CaptureAnalyzer.analyzeFile(before3), CaptureAnalyzer.analyzeFile(after3));
        assertTrue(exp3.kpiDiff().osivExtendedLeases().base() >= 1);
        assertEquals(0L, exp3.kpiDiff().osivExtendedLeases().target());
        assertTrue(exp3.kpiDiff().p95LeaseDurationMs().delta() < 0,
                "OSIV OFF + Fetch Join must cut P95 lease duration");

        // Exp 4: Pool Size Starvation (Pool=1 vs Pool=4 under 4 concurrent 35ms DB holds)
        Path before4;
        try (ConfigurableApplicationContext appP1 = startApp(temp.resolve("exp4-p1"), "exp4_p1_" + System.nanoTime(), false, 1)) {
            seedOrders(appP1, 2);
            get(appP1, "/orders/1/io-in-tx?delayMs=0"); // warm up
            before4 = startCapture(appP1, "exp4-pool-1");
            runConcurrentGets(appP1, "/orders/1/io-in-tx?delayMs=35", 4);
            assertEquals("COMPLETE", stopCapture(appP1).path("completeness").asString());
        }
        Path after4;
        try (ConfigurableApplicationContext appP4 = startApp(temp.resolve("exp4-p4"), "exp4_p4_" + System.nanoTime(), false, 4)) {
            seedOrders(appP4, 2);
            get(appP4, "/orders/1/io-in-tx?delayMs=0"); // warm up
            after4 = startCapture(appP4, "exp4-pool-4");
            runConcurrentGets(appP4, "/orders/1/io-in-tx?delayMs=35", 4);
            assertEquals("COMPLETE", stopCapture(appP4).path("completeness").asString());
        }
        CompareReport exp4 = CompareEngine.compare(CaptureAnalyzer.analyzeFile(before4), CaptureAnalyzer.analyzeFile(after4));
        assertTrue(exp4.kpiDiff().p95AcquireWaitMs().delta() < 0,
                "Expanding pool from 1 to 4 under 4 concurrent requests must slash P95 acquire wait");

        System.out.printf(Locale.ROOT,
                "%n=== PHASE 6 BOTTLENECK BEFORE-AFTER EXPERIMENTS (Hibernate 7.4 + H2) ===%n"
                        + "| Experiment | P95 Acquire Wait (ms) | P95 Lease Hold (ms) | Key Indicator (Before -> After) |%n"
                        + "| --- | --- | --- | --- |%n"
                        + "| Exp 1: External I/O In-Tx vs Out-Tx | %.2f -> %.2f (%.2f) | %.2f -> %.2f (%.2f) | NON_JDBC_RESIDUAL %.2f -> %.2f ms |%n"
                        + "| Exp 2: N+1 vs JOIN FETCH | %.2f -> %.2f (%.2f) | %.2f -> %.2f (%.2f) | N+1 Leases %d -> %d |%n"
                        + "| Exp 3: OSIV ON vs OFF+FetchJoin | %.2f -> %.2f (%.2f) | %.2f -> %.2f (%.2f) | OSIV Leases %d -> %d |%n"
                        + "| Exp 4: Pool Size 1 vs 4 | %.2f -> %.2f (%.2f) | %.2f -> %.2f (%.2f) | Leases %d -> %d |%n",
                exp1.kpiDiff().p95AcquireWaitMs().base(), exp1.kpiDiff().p95AcquireWaitMs().target(), exp1.kpiDiff().p95AcquireWaitMs().delta(),
                exp1.kpiDiff().p95LeaseDurationMs().base(), exp1.kpiDiff().p95LeaseDurationMs().target(), exp1.kpiDiff().p95LeaseDurationMs().delta(),
                attributionMs(exp1, AttributionCategory.NON_JDBC_RESIDUAL, true), attributionMs(exp1, AttributionCategory.NON_JDBC_RESIDUAL, false),
                exp2.kpiDiff().p95AcquireWaitMs().base(), exp2.kpiDiff().p95AcquireWaitMs().target(), exp2.kpiDiff().p95AcquireWaitMs().delta(),
                exp2.kpiDiff().p95LeaseDurationMs().base(), exp2.kpiDiff().p95LeaseDurationMs().target(), exp2.kpiDiff().p95LeaseDurationMs().delta(),
                exp2.kpiDiff().nPlusOneSuspectedLeases().base(), exp2.kpiDiff().nPlusOneSuspectedLeases().target(),
                exp3.kpiDiff().p95AcquireWaitMs().base(), exp3.kpiDiff().p95AcquireWaitMs().target(), exp3.kpiDiff().p95AcquireWaitMs().delta(),
                exp3.kpiDiff().p95LeaseDurationMs().base(), exp3.kpiDiff().p95LeaseDurationMs().target(), exp3.kpiDiff().p95LeaseDurationMs().delta(),
                exp3.kpiDiff().osivExtendedLeases().base(), exp3.kpiDiff().osivExtendedLeases().target(),
                exp4.kpiDiff().p95AcquireWaitMs().base(), exp4.kpiDiff().p95AcquireWaitMs().target(), exp4.kpiDiff().p95AcquireWaitMs().delta(),
                exp4.kpiDiff().p95LeaseDurationMs().base(), exp4.kpiDiff().p95LeaseDurationMs().target(), exp4.kpiDiff().p95LeaseDurationMs().delta(),
                exp4.kpiDiff().totalLeases().base(), exp4.kpiDiff().totalLeases().target());
    }

    private static void runSelectSamples(DataSource ds, int count) throws Exception {
        for (int i = 0; i < count; i++) {
            executeOnce(ds, i);
        }
    }

    private static long recordRound(DataSource ds, long[] samples, int offset, int count) throws Exception {
        long startWall = System.nanoTime();
        for (int i = 0; i < count; i++) {
            long t0 = System.nanoTime();
            executeOnce(ds, offset + i);
            samples[offset + i] = System.nanoTime() - t0;
        }
        return System.nanoTime() - startWall;
    }

    private static BenchStats computeStats(long[] samples, long totalNanos) {
        long[] sorted = Arrays.copyOf(samples, samples.length);
        Arrays.sort(sorted);
        double meanUs = Arrays.stream(sorted).average().orElse(0.0) / 1_000.0;
        double opsPerSec = sorted.length / (totalNanos / 1_000_000_000.0);
        return new BenchStats(
                percentileUs(sorted, 0.50),
                percentileUs(sorted, 0.95),
                percentileUs(sorted, 0.99),
                meanUs,
                opsPerSec);
    }

    private static void executeOnce(DataSource ds, int id) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
            }
        }
    }

    private static double percentileUs(long[] sorted, double q) {
        int idx = Math.min(sorted.length - 1, Math.max(0, (int) Math.ceil(sorted.length * q) - 1));
        return sorted[idx] / 1_000.0;
    }

    private static double attributionMs(CompareReport report, AttributionCategory cat, boolean base) {
        return report.attributionDiff().stream()
                .filter(a -> a.category() == cat)
                .mapToDouble(a -> base ? a.baseTotalMs() : a.targetTotalMs())
                .findFirst().orElse(0.0);
    }

    private static void runConcurrentGets(ConfigurableApplicationContext app, String path, int concurrency) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(concurrency)) {
            List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
            for (int i = 0; i < concurrency; i++) {
                tasks.add(() -> get(app, path));
            }
            for (Future<HttpResponse<String>> f : pool.invokeAll(tasks)) {
                HttpResponse<String> r = f.get();
                assertEquals(200, r.statusCode(), r.body());
            }
        }
    }

    private static ConfigurableApplicationContext startApp(Path capturesDir, String dbName, boolean osiv, int poolSize) {
        return new SpringApplicationBuilder(OsivTestApplication.class)
                .run(
                        "--server.port=0",
                        "--server.address=127.0.0.1",
                        "--spring.main.banner-mode=off",
                        "--spring.application.name=phase6-exp-app",
                        "--spring.datasource.url=jdbc:h2:mem:" + dbName + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                        "--spring.datasource.username=sa",
                        "--spring.datasource.password=",
                        "--spring.datasource.hikari.pool-name=exp-pool-" + poolSize,
                        "--spring.datasource.hikari.maximum-pool-size=" + poolSize,
                        "--spring.datasource.hikari.connection-timeout=5000",
                        "--spring.jpa.hibernate.ddl-auto=create-drop",
                        "--spring.jpa.open-in-view=" + osiv,
                        "--scree.control.enabled=true",
                        "--scree.captures.dir=" + capturesDir,
                        "--scree.lock-polling.enabled=false"
                );
    }

    private static void seedOrders(ConfigurableApplicationContext app, int count) {
        TestOrderRepository repo = app.getBean(TestOrderRepository.class);
        for (long i = 1; i <= count; i++) {
            repo.saveAndFlush(new TestOrder(i, "CREATED",
                    List.of(new TestOrderItem("sku-" + i + "-a"), new TestOrderItem("sku-" + i + "-b"))));
        }
    }

    private static Path startCapture(ConfigurableApplicationContext app, String label)
            throws IOException, InterruptedException {
        HttpResponse<String> resp = postJson(app, "/internal/scree/captures/start",
                "{\"label\":\"" + label + "\",\"sqlFingerprintMode\":\"NORMALIZED\"}");
        assertEquals(202, resp.statusCode(), resp.body());
        return Path.of(JSON.readTree(resp.body()).path("eventsPath").asString());
    }

    private static JsonNode stopCapture(ConfigurableApplicationContext app)
            throws IOException, InterruptedException {
        long deadline = System.currentTimeMillis() + 2_000L;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> st = get(app, "/internal/scree/status");
            if (st.statusCode() == 200) {
                JsonNode cur = JSON.readTree(st.body()).path("currentCapture");
                if (cur.isMissingNode() || cur.isNull() || cur.path("openLeases").asLong(0) == 0L) {
                    break;
                }
            }
            Thread.sleep(15);
        }
        // Allow Tomcat worker threads to exit CaptureRequestFilter.finally after writing HTTP 200.
        Thread.sleep(30);
        HttpResponse<String> resp = postJson(app, "/internal/scree/captures/stop", "");
        assertEquals(200, resp.statusCode(), resp.body());
        return JSON.readTree(resp.body());
    }

    private static HttpResponse<String> get(ConfigurableApplicationContext app, String path)
            throws IOException, InterruptedException {
        String port = app.getEnvironment().getRequiredProperty("local.server.port");
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(ConfigurableApplicationContext app, String path, String json)
            throws IOException, InterruptedException {
        String port = app.getEnvironment().getRequiredProperty("local.server.port");
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private record BenchStats(double p50Us, double p95Us, double p99Us, double meanUs, double opsPerSec) {}
}
