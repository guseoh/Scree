package io.github.guseoh.scree.starter;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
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

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StarterJpaOsivIntegrationTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = new JsonMapper();

    @TempDir Path temp;

    @Test
    void osivEnabledDetectsPostCommitLazyLoadAndResidualExtension() throws Exception {
        Path capturesDir = temp.resolve("osiv-on");
        String dbName = "osiv_on_" + System.nanoTime();
        try (ConfigurableApplicationContext app = startApp(capturesDir, dbName, true, 2)) {
            seedOrder(app);
            Path eventsPath = startCapture(app, "osiv-on-run");

            HttpResponse<String> resp = get(app, "/orders/1/osiv-lazy?delayMs=45");
            assertEquals(200, resp.statusCode(), resp.body());
            assertTrue(resp.body().contains("2"));

            JsonNode stop = stopCapture(app);
            assertEquals("COMPLETE", stop.path("completeness").asString());

            AnalyzedCapture analyzed = CaptureAnalyzer.analyzeFile(eventsPath);
            assertFalse(analyzed.transactions().isEmpty());
            assertTrue(analyzed.transactions().stream().allMatch(t -> "JPA".equals(t.managerType())),
                    "Expected JpaTransactionManager to be recorded as managerType=JPA");

            AnalyzedCapture.ConnectionLeaseRecord lease = analyzed.leases().getFirst();
            assertTrue(lease.osivExtended(), "Expected OSIV-extended lease with post-tx residual & lazy SELECT");
            assertEquals(lease.durationNanos(),
                    analyzed.timeSlices().stream()
                            .filter(s -> s.leaseId() == lease.leaseId())
                            .mapToLong(AnalyzedCapture.LeaseTimeSliceRecord::durationNanos)
                            .sum(),
                    "Exclusive attribution sum invariant must hold on OSIV lease");

            boolean hasPostTxLazySelect = analyzed.jdbcOperations().stream()
                    .anyMatch(op -> op.leaseId() == lease.leaseId()
                            && "JDBC_EXECUTE".equals(op.category())
                            && op.transactionId() == null);
            assertTrue(hasPostTxLazySelect, "Expected lazy SELECT with null transactionId after commit");
        }
    }

    @Test
    void osivDisabledReleasesLeaseBeforeControllerDelayAndIsolatesLazyException() throws Exception {
        Path capturesDir = temp.resolve("osiv-off");
        String dbName = "osiv_off_" + System.nanoTime();
        try (ConfigurableApplicationContext app = startApp(capturesDir, dbName, false, 2)) {
            seedOrder(app);

            // 1. Fetch-join with 50ms controller delay after @Transactional finishes
            Path events1 = startCapture(app, "osiv-off-fetch-join");
            HttpResponse<String> okResp = get(app, "/orders/1/fetch-join?delayMs=50");
            assertEquals(200, okResp.statusCode(), okResp.body());
            assertEquals("COMPLETE", stopCapture(app).path("completeness").asString());

            AnalyzedCapture a1 = CaptureAnalyzer.analyzeFile(events1);
            AnalyzedCapture.ConnectionLeaseRecord lease1 = a1.leases().getFirst();
            assertFalse(lease1.osivExtended(), "OSIV OFF must release lease before post-tx controller delay");
            AnalyzedCapture.HttpRequestRecord req1 = a1.requests().getFirst();
            long postLeaseGapNanos = req1.endOffsetNanos() - lease1.endOffsetNanos();
            assertTrue(postLeaseGapNanos >= Duration.ofMillis(40).toNanos(),
                    "OSIV OFF lease must close before 50ms post-tx controller delay (gap=" + postLeaseGapNanos + "ns)");

            // 2. Lazy access outside tx triggers 500 LazyInitializationException without breaking capture
            Path events2 = startCapture(app, "osiv-off-lazy-error");
            HttpResponse<String> errResp = get(app, "/orders/1/osiv-lazy?delayMs=0");
            assertEquals(500, errResp.statusCode());
            assertEquals("COMPLETE", stopCapture(app).path("completeness").asString());
            AnalyzedCapture a2 = CaptureAnalyzer.analyzeFile(events2);
            assertEquals("FAILURE", a2.requests().getFirst().outcome());
        }
    }

    @Test
    void recordsHibernateDirtyCheckFlushAndRequiresNewBoundaries() throws Exception {
        Path capturesDir = temp.resolve("flush-and-rn");
        String dbName = "flush_rn_" + System.nanoTime();
        try (ConfigurableApplicationContext app = startApp(capturesDir, dbName, false, 2)) {
            seedOrder(app);

            // Dirty-check flush emits UPDATE on commit
            Path flushEvents = startCapture(app, "dirty-flush");
            HttpResponse<String> flushResp = post(app, "/orders/1/status", "SHIPPED");
            assertEquals(200, flushResp.statusCode(), flushResp.body());
            assertEquals("COMPLETE", stopCapture(app).path("completeness").asString());

            AnalyzedCapture flushAnalyzed = CaptureAnalyzer.analyzeFile(flushEvents);
            assertTrue(flushAnalyzed.jdbcOperations().stream()
                    .anyMatch(op -> "JDBC_EXECUTE".equals(op.category())
                            && "UPDATE".equals(op.sqlKind())),
                    "Expected Hibernate dirty-check UPDATE SQL");
            assertEquals("COMMITTED", flushAnalyzed.transactions().getFirst().outcome());

            // REQUIRES_NEW produces two distinct JPA transactions & two distinct leases
            Path rnEvents = startCapture(app, "requires-new");
            HttpResponse<String> rnResp = post(app, "/orders/1/requires-new", "AUDITED");
            assertEquals(200, rnResp.statusCode(), rnResp.body());
            assertEquals("COMPLETE", stopCapture(app).path("completeness").asString());

            AnalyzedCapture rnAnalyzed = CaptureAnalyzer.analyzeFile(rnEvents);
            assertEquals(2, rnAnalyzed.transactions().size(),
                    "REQUIRES_NEW should produce 2 distinct JPA transactions");
            assertEquals(2, rnAnalyzed.leases().size(),
                    "REQUIRES_NEW should acquire 2 separate physical leases");
            assertTrue(rnAnalyzed.transactions().stream().allMatch(t -> "JPA".equals(t.managerType())));
            assertTrue(rnAnalyzed.transactions().stream().allMatch(t -> "COMMITTED".equals(t.outcome())));

            // Final UPDATE in outer tx after inner tx resumed must carry outer txId
            long outerTxId = rnAnalyzed.transactions().getFirst().transactionId();
            assertTrue(rnAnalyzed.jdbcOperations().stream()
                    .anyMatch(op -> "UPDATE".equals(op.sqlKind())
                            && Long.valueOf(outerTxId).equals(op.transactionId())),
                    "Post-inner outer UPDATE must retain outer transactionId without ambiguity");
        }
    }

    private static ConfigurableApplicationContext startApp(Path capturesDir, String dbName,
                                                             boolean osiv, int poolSize) {
        return new SpringApplicationBuilder(OsivTestApplication.class)
                .properties(
                        "server.port=0",
                        "server.address=127.0.0.1",
                        "spring.main.banner-mode=off",
                        "spring.application.name=osiv-test-app",
                        "spring.datasource.url=jdbc:h2:mem:" + dbName + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=",
                        "spring.datasource.hikari.pool-name=h2-osiv-pool",
                        "spring.datasource.hikari.maximum-pool-size=" + poolSize,
                        "spring.jpa.hibernate.ddl-auto=create-drop",
                        "spring.jpa.open-in-view=" + osiv,
                        "scree.control.enabled=true",
                        "scree.captures.dir=" + capturesDir,
                        "scree.lock-polling.enabled=false"
                )
                .run();
    }

    private static void seedOrder(ConfigurableApplicationContext app) {
        TestOrderRepository repo = app.getBean(TestOrderRepository.class);
        TestOrder order = new TestOrder(1L, "CREATED",
                List.of(new TestOrderItem("sku-1"), new TestOrderItem("sku-2")));
        repo.saveAndFlush(order);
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
        HttpResponse<String> resp = postJson(app, "/internal/scree/captures/stop", "");
        assertEquals(200, resp.statusCode(), resp.body());
        return JSON.readTree(resp.body());
    }

    private static HttpResponse<String> get(ConfigurableApplicationContext app, String path)
            throws IOException, InterruptedException {
        String port = app.getEnvironment().getRequiredProperty("local.server.port");
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(ConfigurableApplicationContext app, String path, String body)
            throws IOException, InterruptedException {
        String port = app.getEnvironment().getRequiredProperty("local.server.port");
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(ConfigurableApplicationContext app, String path, String json)
            throws IOException, InterruptedException {
        String port = app.getEnvironment().getRequiredProperty("local.server.port");
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
