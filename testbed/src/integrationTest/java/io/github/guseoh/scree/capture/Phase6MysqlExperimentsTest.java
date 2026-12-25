package io.github.guseoh.scree.capture;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.CompareEngine;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.analyzer.model.AttributionCategory;
import io.github.guseoh.scree.analyzer.model.CompareReport;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import io.github.guseoh.scree.testbed.TestbedApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 6 real MySQL 8.4.9 (InnoDB) Before-After engineering experiments:
 * N+1 vs Fetch Join, Hot Row Lock Contention, and External I/O Inside vs Outside @Transactional.
 */
@Testcontainers
class Phase6MysqlExperimentsTest {
    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.9")
            .withDatabaseName("scree")
            .withUsername("scree")
            .withPassword("local-db-password-canary")
            .withEnv("MYSQL_ROOT_HOST", "%")
            .withCommand("--performance-schema=ON");

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = new JsonMapper();

    @TempDir Path temp;

    @Test
    void mysqlExpA_nPlusOneVsFetchJoinBeforeAfter() throws Exception {
        try (ConfigurableApplicationContext app = startApp(temp.resolve("mysql-n1"), false, 2)) {
            assertEquals(200, get(app, "/jpa/orders/fetch-join-all").statusCode()); // warm up

            Path before = startCapture(app, "mysql-n1-before");
            HttpResponse<String> r1 = get(app, "/jpa/orders/n-plus-one");
            assertEquals(200, r1.statusCode(), r1.body());
            assertEquals("COMPLETE", stopCapture(app).path("completeness").asString());

            Path after = startCapture(app, "mysql-fetch-join-after");
            HttpResponse<String> r2 = get(app, "/jpa/orders/fetch-join-all");
            assertEquals(200, r2.statusCode(), r2.body());
            assertEquals(r1.body(), r2.body());
            assertEquals("COMPLETE", stopCapture(app).path("completeness").asString());

            CompareReport report = CompareEngine.compare(
                    CaptureAnalyzer.analyzeFile(before, 3),
                    CaptureAnalyzer.analyzeFile(after, 3));
            assertTrue(report.kpiDiff().nPlusOneSuspectedLeases().base() >= 1);
            assertEquals(0L, report.kpiDiff().nPlusOneSuspectedLeases().target());
            assertTrue(report.sqlDiffs().stream()
                    .anyMatch(d -> d.status() == CompareReport.SqlDiffStatus.REMOVED_IN_TARGET
                            && d.baseCount() >= 3),
                    "Repeated order_items lazy SELECT must be marked REMOVED_IN_TARGET");
        }
    }

    @Test
    void mysqlExpB_hotRowLockHoldReductionBeforeAfter() throws Exception {
        ensureHotRow(9501);
        Path before = runHotRowLockScenario(temp.resolve("hot-row-before.jsonl"), 300);
        Path after = runHotRowLockScenario(temp.resolve("hot-row-after.jsonl"), 10);

        AnalyzedCapture base = CaptureAnalyzer.analyzeFile(before);
        AnalyzedCapture target = CaptureAnalyzer.analyzeFile(after);
        CompareReport report = CompareEngine.compare(base, target);

        assertTrue(base.overview().lockWaitObservations() >= 1,
                "Before run (300ms row lock hold) must observe InnoDB lock waits");
        assertTrue(report.kpiDiff().lockWaitObservations().delta() < 0,
                "Reducing hot-row lock hold from 300ms to 10ms must reduce lock wait observations");
        assertTrue(report.kpiDiff().p95LeaseDurationMs().delta() < 0,
                "Reducing hot-row lock hold must cut P95 lease duration");
    }

    @Test
    void mysqlExpC_externalIoInsideVsOutsideTransaction() throws Exception {
        try (ConfigurableApplicationContext app = startApp(temp.resolve("mysql-io"), false, 2)) {
            assertEquals(200, get(app, "/jpa/orders/1/io-out-tx?delayMs=0").statusCode()); // warm up

            Path before = startCapture(app, "mysql-io-in-tx");
            runConcurrentGets(app, "/jpa/orders/1/io-in-tx?delayMs=55", 4);
            assertEquals("COMPLETE", stopCapture(app).path("completeness").asString());

            Path after = startCapture(app, "mysql-io-out-tx");
            runConcurrentGets(app, "/jpa/orders/1/io-out-tx?delayMs=55", 4);
            assertEquals("COMPLETE", stopCapture(app).path("completeness").asString());

            CompareReport report = CompareEngine.compare(
                    CaptureAnalyzer.analyzeFile(before),
                    CaptureAnalyzer.analyzeFile(after));
            double resBefore = attributionMs(report, AttributionCategory.NON_JDBC_RESIDUAL, true);
            double resAfter = attributionMs(report, AttributionCategory.NON_JDBC_RESIDUAL, false);
            assertTrue(resAfter < resBefore,
                    "Moving external I/O outside @Transactional must drop NON_JDBC_RESIDUAL on MySQL");
            assertTrue(report.kpiDiff().p95LeaseDurationMs().delta() < 0,
                    "Moving external I/O outside @Transactional must drop P95 lease duration on MySQL");
        }
    }

    private Path runHotRowLockScenario(Path eventsPath, long holdMs) throws Exception {
        CaptureConfig config = new CaptureConfig("hot-row-" + holdMs + "ms", List.of("phase6"),
                2048, Duration.ofSeconds(5), Duration.ofMillis(50), 128,
                SqlFingerprintMode.NORMALIZED, "hot-row-pool", 2, 30);
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("hot-row-pool");
        hikari.setJdbcUrl(MYSQL.getJdbcUrl());
        hikari.setUsername(MYSQL.getUsername());
        hikari.setPassword(MYSQL.getPassword());
        hikari.setMaximumPoolSize(2);
        hikari.setConnectionTimeout(5_000L);

        try (HikariDataSource pool = new HikariDataSource(hikari);
             CaptureSession session = CaptureSession.open(eventsPath, config);
             MySqlLockPoller poller = new MySqlLockPoller(session,
                     () -> DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword()), 30);
             ExecutorService exec = Executors.newFixedThreadPool(2)) {
            InstrumentedDataSource ds = new InstrumentedDataSource(pool, pool.getPoolName(), session);
            poller.start();

            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch waiterReady = new CountDownLatch(1);
            Future<Void> blocker = exec.submit(() -> {
                try (Connection c = ds.getConnection()) {
                    c.setAutoCommit(false);
                    try (PreparedStatement ps = c.prepareStatement("SELECT entry_value FROM entries WHERE id = ? FOR UPDATE")) {
                        ps.setInt(1, 9501);
                        try (ResultSet rs = ps.executeQuery()) {
                            assertTrue(rs.next());
                        }
                    }
                    locked.countDown();
                    assertTrue(waiterReady.await(5, TimeUnit.SECONDS));
                    Thread.sleep(holdMs);
                    c.commit();
                }
                return null;
            });
            Future<Void> waiter = exec.submit(() -> {
                assertTrue(locked.await(5, TimeUnit.SECONDS));
                try (Connection c = ds.getConnection()) {
                    c.setAutoCommit(false);
                    waiterReady.countDown();
                    try (PreparedStatement ps = c.prepareStatement("UPDATE entries SET entry_value = ? WHERE id = ?")) {
                        ps.setString(1, "updated-" + holdMs);
                        ps.setInt(2, 9501);
                        assertEquals(1, ps.executeUpdate());
                    }
                    c.commit();
                }
                return null;
            });
            blocker.get(15, TimeUnit.SECONDS);
            waiter.get(15, TimeUnit.SECONDS);
            poller.close();
        }
        return eventsPath;
    }

    private static void ensureHotRow(int id) throws SQLException {
        try (Connection conn = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS entries (id INT PRIMARY KEY, entry_value VARCHAR(100) NOT NULL)");
            try (PreparedStatement ps = conn.prepareStatement("INSERT IGNORE INTO entries (id, entry_value) VALUES (?, 'hot-seed')")) {
                ps.setInt(1, id);
                ps.executeUpdate();
            }
        }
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

    private static ConfigurableApplicationContext startApp(Path capturesDir, boolean osiv, int poolSize) {
        return new SpringApplicationBuilder(TestbedApplication.class).run(
                "--server.port=0",
                "--server.address=127.0.0.1",
                "--server.tomcat.threads.max=4",
                "--server.tomcat.threads.min-spare=2",
                "--spring.main.banner-mode=off",
                "--spring.sql.init.mode=always",
                "--spring.datasource.url=" + MYSQL.getJdbcUrl(),
                "--spring.datasource.username=" + MYSQL.getUsername(),
                "--spring.datasource.password=" + MYSQL.getPassword(),
                "--spring.datasource.hikari.maximum-pool-size=" + poolSize,
                "--spring.datasource.hikari.connection-timeout=5000",
                "--spring.jpa.open-in-view=" + osiv,
                "--scree.control.enabled=true",
                "--scree.captures.dir=" + capturesDir
        );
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
}
