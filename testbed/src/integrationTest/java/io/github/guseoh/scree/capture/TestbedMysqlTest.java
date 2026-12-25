package io.github.guseoh.scree.capture;

import com.mysql.cj.jdbc.JdbcConnection;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.analyzer.model.AnalyzedCapture;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import io.github.guseoh.scree.server.ingest.JsonlTailIngester;
import io.github.guseoh.scree.server.store.SqliteCaptureStore;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import javax.sql.DataSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
class TestbedMysqlTest {
    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.9")
            .withDatabaseName("scree")
            .withUsername("scree")
            .withPassword("local-db-password-canary")
            .withEnv("MYSQL_ROOT_HOST", "%")
            .withCommand("--performance-schema=ON", "--performance-schema-instrument=wait/io/socket/%=ON",
                    "--general-log=ON", "--log-output=TABLE");
    private static final Duration DRAIN = Duration.ofSeconds(5);
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    @TempDir Path temp;

    @Test
    void httpReadCommitRollbackAndDirectReadCorrelateWithNormalizedSql() throws Exception {
        HttpResponse<String> baseline;
        try (ConfigurableApplicationContext app = startApp(null)) {
            baseline = request(app, "/entries/1", null);
            assertEquals(200, baseline.statusCode());
            assertNull(app.getBeanProvider(CaptureSession.class).getIfAvailable());
        }

        Path file = temp.resolve("http.jsonl");
        try (ConfigurableApplicationContext app = startApp(file)) {
            HttpResponse<String> enabled = request(app, "/entries/1?discard=private-query", null);
            assertEquals(baseline.statusCode(), enabled.statusCode());
            assertEquals(baseline.body(), enabled.body());
            assertEquals(200, request(app, "/entries/20", "private-committed-value").statusCode());
            assertEquals(409, request(app, "/rollback/21", "private-rolled-back-value").statusCode());
            assertEquals("private-committed-value", request(app, "/direct/20", null).body());
            try (Connection observer = applicationConnection()) {
                assertEquals(1, queryLong(observer, "SELECT COUNT(*) FROM entries WHERE id = 20"));
                assertEquals(0, queryLong(observer, "SELECT COUNT(*) FROM entries WHERE id = 21"));
            }
        }
        List<JsonNode> events = completeEvents(file);
        JsonNode read = requestEvent(events, "GET", "/entries/{id}");
        JsonNode write = requestEvent(events, "POST", "/entries/{id}");
        JsonNode rollback = requestEvent(events, "POST", "/rollback/{id}");
        JsonNode direct = requestEvent(events, "GET", "/direct/{id}");
        assertTransaction(events, read, "COMMIT");
        assertTransaction(events, write, "COMMIT");
        assertTransaction(events, rollback, "ROLLBACK");
        assertEquals(409, rollback.path("httpStatus").asInt());
        assertEquals("FAILURE", rollback.path("outcome").asString());

        assertEquals(rollback.path("jvmThreadId"), direct.path("jvmThreadId"));
        assertNotEquals(rollback.path("requestId"), direct.path("requestId"));
        List<JsonNode> directEvents = forRequest(events, direct);
        assertFalse(directEvents.stream().anyMatch(e -> e.has("transactionId") || e.has("acquiredTransactionId")));
        JsonNode directExec = one(directEvents, "JDBC_EXECUTE");
        assertEquals(16, directExec.path("sqlFingerprint").asString().length());
        assertEquals("SELECT", directExec.path("sqlKind").asString());
        assertEquals("SELECT entry_value FROM entries WHERE id = ?", directExec.path("sqlTemplate").asString());
        one(directEvents, "LEASE_RELEASE");

        JsonNode writeExec = one(forRequest(events, write), "JDBC_EXECUTE");
        assertEquals("INSERT", writeExec.path("sqlKind").asString());
        assertEquals("INSERT INTO entries (id, entry_value) VALUES (?, ?)", writeExec.path("sqlTemplate").asString());

        String json = Files.readString(file);
        for (String excluded : List.of("private-query", "private-committed-value", "private-rolled-back-value",
                "private-authorization", "Testbed rollback", "/entries/20")) {
            assertFalse(json.contains(excluded), excluded);
        }
        assertFalse(json.contains(MYSQL.getPassword()), "Capture contains the Testbed password");
    }

    @Test
    void dynamicControlApiRunsMultipleCapturesWithoutRestart() throws Exception {
        Path capturesDir = temp.resolve("dynamic-captures");
        try (ConfigurableApplicationContext app = startDynamicApp(capturesDir)) {
            HttpResponse<String> statusBefore = request(app, "/internal/scree/status", null);
            assertEquals(200, statusBefore.statusCode());
            assertEquals("IDLE", JSON.readTree(statusBefore.body()).path("state").asString());

            // First capture: HASH_ONLY mode must suppress sqlTemplate while retaining fingerprint & kind
            HttpResponse<String> start1 = postJson(app, "/internal/scree/captures/start",
                    """
                    {"label":"first-run","tags":["hash-only"],"sqlFingerprintMode":"HASH_ONLY"}
                    """);
            assertEquals(202, start1.statusCode());
            JsonNode start1Body = JSON.readTree(start1.body());
            Path events1 = Path.of(start1Body.path("eventsPath").asString());
            assertEquals(200, request(app, "/direct/1", null).statusCode());

            HttpResponse<String> stop1 = postJson(app, "/internal/scree/captures/stop", "");
            assertEquals(200, stop1.statusCode());
            JsonNode stop1Body = JSON.readTree(stop1.body());
            assertEquals("COMPLETE", stop1Body.path("completeness").asString());
            assertTrue(Files.exists(events1.resolveSibling("meta.json")));

            List<JsonNode> firstEvents = completeEvents(events1);
            JsonNode exec1 = one(firstEvents, "JDBC_EXECUTE");
            assertEquals(16, exec1.path("sqlFingerprint").asString().length());
            assertEquals("SELECT", exec1.path("sqlKind").asString());
            assertFalse(exec1.has("sqlTemplate"));

            // Second capture without restart: NORMALIZED mode records template
            HttpResponse<String> start2 = postJson(app, "/internal/scree/captures/start",
                    """
                    {"label":"second-run","tags":["normalized"],"sqlFingerprintMode":"NORMALIZED"}
                    """);
            assertEquals(202, start2.statusCode());
            JsonNode start2Body = JSON.readTree(start2.body());
            assertNotEquals(start1Body.path("captureId"), start2Body.path("captureId"));
            Path events2 = Path.of(start2Body.path("eventsPath").asString());
            assertEquals(200, request(app, "/entries/1", null).statusCode());

            HttpResponse<String> stop2 = postJson(app, "/internal/scree/captures/stop", "");
            assertEquals(200, stop2.statusCode());
            assertEquals("COMPLETE", JSON.readTree(stop2.body()).path("completeness").asString());

            List<JsonNode> secondEvents = completeEvents(events2);
            JsonNode exec2 = one(secondEvents, "JDBC_EXECUTE");
            assertEquals(exec1.path("sqlFingerprint"), exec2.path("sqlFingerprint"));
            assertEquals("SELECT entry_value FROM entries WHERE id = ?", exec2.path("sqlTemplate").asString());
        }
    }

    @Test
    void failedBeginAndNextRequestOnTheSameThreadHaveSeparateContexts() throws Exception {
        Path file = temp.resolve("failed-begin.jsonl");
        try (ConfigurableApplicationContext app = startApp(file)) {
            DataSource ds = app.getBean(DataSource.class);
            assertInstanceOf(InstrumentedDataSource.class, ds);
            HikariDataSource pool = ds.unwrap(HikariDataSource.class);
            try (Connection held = pool.getConnection()) {
                assertEquals(500, request(app, "/entries/1", null).statusCode());
            }
            assertEquals(200, request(app, "/direct/1", null).statusCode());
        }

        List<JsonNode> events = completeEvents(file);
        JsonNode failed = requestEvent(events, "GET", "/entries/{id}");
        JsonNode next = requestEvent(events, "GET", "/direct/{id}");
        assertEquals(failed.path("jvmThreadId"), next.path("jvmThreadId"));
        assertNotEquals(failed.path("requestId"), next.path("requestId"));
        List<JsonNode> failedEvents = forRequest(events, failed);
        JsonNode before = phase(failedEvents, "BEFORE_BEGIN");
        JsonNode acquisition = one(failedEvents, "LEASE_ACQUIRE");
        JsonNode after = phase(failedEvents, "AFTER_BEGIN");
        assertEquals(before.path("transactionId"), after.path("transactionId"));
        assertEquals(before.path("transactionId"), acquisition.path("transactionId"));
        assertEquals("FAILURE", after.path("outcome").asString());
        assertEquals("FAILURE", acquisition.path("outcome").asString());
        assertFalse(acquisition.has("leaseId"));
        assertOrder(before, acquisition, after);
        assertFalse(forRequest(events, next).stream().anyMatch(e -> e.has("transactionId")));
    }

    @Test
    void poolReuseTimeoutAndWrapperSemanticsUseRealConnections() throws Exception {
        Path file = temp.resolve("leases.jsonl");
        try (Connection setup = applicationConnection(); Statement statement = setup.createStatement()) {
            statement.execute("CREATE PROCEDURE scree_echo() SELECT 1");
        }
        long firstSession;
        long secondSession;
        try (HikariDataSource pool = createPool();
             CaptureSession capture = CaptureSession.open(file, 512, DRAIN)) {
            InstrumentedDataSource dataSource = new InstrumentedDataSource(pool, pool.getPoolName(), capture);
            assertEquals(pool.isWrapperFor(HikariDataSource.class), dataSource.isWrapperFor(HikariDataSource.class));
            assertSame(pool, dataSource.unwrap(HikariDataSource.class));
            Connection first = dataSource.getConnection();
            try (first; Statement statement = first.createStatement()) {
                firstSession = queryLong(first, "SELECT CONNECTION_ID()");
                assertSame(first, statement.getConnection());
                assertSame(first, first.unwrap(Connection.class));
                assertTrue(first.isWrapperFor(JdbcConnection.class));
                assertEquals(firstSession, first.unwrap(JdbcConnection.class).getId());
                statement.addBatch("SET @scree_batch = 1");
                assertEquals(1, statement.executeBatch().length);
                assertThrows(SQLTransientConnectionException.class, dataSource::getConnection);
            }
            first.close();
            try (Connection second = dataSource.getConnection();
                 PreparedStatement statement = second.prepareStatement("SELECT CONNECTION_ID()")) {
                assertSame(second, statement.getConnection());
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    secondSession = result.getLong(1);
                }
                try (CallableStatement call = second.prepareCall("{call scree_echo()}");
                     ResultSet result = call.executeQuery()) {
                    assertSame(second, call.getConnection());
                    assertTrue(result.next());
                    assertEquals(1, result.getLong(1));
                }
            }
            SQLException poolFailure = assertThrows(SQLException.class,
                    () -> pool.getConnection(MYSQL.getUsername(), MYSQL.getPassword()));
            SQLException wrappedFailure = assertThrows(SQLException.class,
                    () -> dataSource.getConnection(MYSQL.getUsername(), MYSQL.getPassword()));
            assertEquals(poolFailure.getClass(), wrappedFailure.getClass());
            assertEquals(poolFailure.getSQLState(), wrappedFailure.getSQLState());
            assertEquals(0, pool.getHikariPoolMXBean().getActiveConnections());
        }
        assertEquals(firstSession, secondSession);
        List<JsonNode> events = completeEvents(file);
        List<JsonNode> acquisitions = ofType(events, "LEASE_ACQUIRE");
        assertEquals(4, acquisitions.size());
        JsonNode first = acquisitions.get(0);
        JsonNode timeout = acquisitions.get(1);
        JsonNode second = acquisitions.get(2);
        assertNotEquals(first.path("leaseId"), second.path("leaseId"));
        assertEquals(firstSession, first.path("mysqlConnectionId").asLong());
        assertEquals(secondSession, second.path("mysqlConnectionId").asLong());
        assertEquals("AVAILABLE", first.path("mysqlSessionStatus").asString());
        assertEquals("FAILURE", timeout.path("outcome").asString());
        assertFalse(timeout.has("leaseId"));
        assertNotEquals(first.path("acquireAttemptId"), timeout.path("acquireAttemptId"));
        assertTrue(timeout.path("durationNanos").asLong() >= Duration.ofMillis(250).toNanos());
        assertFalse(acquisitions.getLast().has("leaseId"));
        assertEquals(4, ofType(events, "JDBC_EXECUTE").size());
        List<JsonNode> releases = ofType(events, "LEASE_RELEASE");
        assertEquals(2, releases.size());
        assertEquals(first.path("leaseId"), releases.getFirst().path("leaseId"));
        assertEquals(second.path("leaseId"), releases.getLast().path("leaseId"));
        assertOrder(first, timeout, releases.getFirst(), second, releases.getLast());
    }

    @Test
    void connectorSessionIdDoesNotSendSqlOrProtocolTrafficOnTheHeldLease() throws SQLException {
        try (HikariDataSource pool = createPool();
             Connection held = pool.getConnection();
             Connection observer = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword())) {
            assertTrue(MYSQL.getDockerImageName().contains("8.4.9"));
            long expected = queryLong(held, "SELECT CONNECTION_ID()");
            ServerTraffic before = traffic(observer, expected);
            assertEquals(OptionalLong.of(expected), ConnectorJSessionId.read(held));
            assertEquals(OptionalLong.of(expected), ConnectorJSessionId.read(held));
            ServerTraffic after = traffic(observer, expected);
            assertEquals(before, after);

            assertEquals(1, queryLong(held, "SELECT 1"));
            ServerTraffic positiveControl = traffic(observer, expected);
            assertTrue(positiveControl.loggedCommands() > after.loggedCommands());
            assertTrue(positiveControl.bytesRead() > after.bytesRead());
            assertTrue(positiveControl.bytesWritten() > after.bytesWritten());
            assertTrue(queryString(observer, "SELECT VERSION()").startsWith("8.4.9"));
        }
    }

    @Test
    void correlatesControlledInnodbRowLockBetweenTwoLeases() throws Exception {
        ensureLockTestRow(9001);
        Path eventsPath = temp.resolve("lock-two-leases.jsonl");
        Path dbPath = temp.resolve("lock-two-leases.db");
        CaptureConfig config = new CaptureConfig("innodb-lock-two", List.of("phase3"), 2048, DRAIN,
                Duration.ofMillis(50), 128, SqlFingerprintMode.NORMALIZED, "scree-lock-pool", 2, 30);

        String captureId;
        long blockerConnId;
        long waiterConnId;
        try (HikariDataSource pool = createPoolWithSize(2, 5_000L);
             CaptureSession session = CaptureSession.open(eventsPath, config);
             MySqlLockPoller poller = new MySqlLockPoller(session,
                     () -> DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword()), 30);
             ExecutorService exec = Executors.newFixedThreadPool(2)) {
            captureId = session.captureId();
            InstrumentedDataSource ds = new InstrumentedDataSource(pool, pool.getPoolName(), session);
            poller.start();

            CountDownLatch blockerLocked = new CountDownLatch(1);
            CountDownLatch waiterReady = new CountDownLatch(1);

            Future<Long> blocker = exec.submit(() -> {
                try (Connection conn = ds.getConnection()) {
                    conn.setAutoCommit(false);
                    long cid = conn.unwrap(JdbcConnection.class).getId();
                    try (PreparedStatement ps = conn.prepareStatement("SELECT entry_value FROM entries WHERE id = ? FOR UPDATE")) {
                        ps.setInt(1, 9001);
                        try (ResultSet rs = ps.executeQuery()) {
                            assertTrue(rs.next());
                        }
                    }
                    blockerLocked.countDown();
                    assertTrue(waiterReady.await(5, TimeUnit.SECONDS));
                    Thread.sleep(450); // hold row lock long enough for deterministic 30ms polling
                    conn.commit();
                    return cid;
                }
            });

            Future<Long> waiter = exec.submit(() -> {
                assertTrue(blockerLocked.await(5, TimeUnit.SECONDS));
                try (Connection conn = ds.getConnection()) {
                    conn.setAutoCommit(false);
                    long cid = conn.unwrap(JdbcConnection.class).getId();
                    waiterReady.countDown();
                    try (PreparedStatement ps = conn.prepareStatement("UPDATE entries SET entry_value = ? WHERE id = ?")) {
                        ps.setString(1, "updated-after-lock");
                        ps.setInt(2, 9001);
                        assertEquals(1, ps.executeUpdate());
                    }
                    conn.commit();
                    return cid;
                }
            });

            blockerConnId = blocker.get(15, TimeUnit.SECONDS);
            waiterConnId = waiter.get(15, TimeUnit.SECONDS);
            assertNotEquals(blockerConnId, waiterConnId);
            poller.close();
        }

        try (SqliteCaptureStore store = new SqliteCaptureStore(dbPath)) {
            store.initialize();
            try (JsonlTailIngester ingester = new JsonlTailIngester(captureId, eventsPath, store, null, null)) {
                assertTrue(ingester.pollOnce());
            }
            var analyzed = CaptureAnalyzer.analyzeFile(eventsPath);
            assertEquals("COMPLETE", analyzed.overview().completeness());
            assertTrue(analyzed.lockPollSamples().size() >= 3);
            assertFalse(analyzed.lockWaitEdges().isEmpty(), "Expected at least one InnoDB lock wait observation");

            var locks = store.findLocks(captureId).orElseThrow();
            assertTrue(locks.polling().enabled());
            assertEquals(30, locks.polling().configuredIntervalMs());
            assertFalse(locks.edges().isEmpty());
            var edge = locks.edges().getFirst();
            assertEquals("MATCHED", edge.waiterMappingStatus());
            assertEquals("MATCHED", edge.blockerMappingStatus());
            assertEquals("entries", edge.lockTable());
            assertEquals("RECORD", edge.lockType());

            var waiterLease = analyzed.leases().stream()
                    .filter(l -> Long.valueOf(waiterConnId).equals(l.mysqlConnectionId()))
                    .findFirst().orElseThrow();
            assertTrue(waiterLease.hasLockWait());
            var detail = store.findLeaseDetail(captureId, waiterLease.leaseId()).orElseThrow();
            // Non-subtraction & exclusive attribution invariant
            assertEquals(detail.durationNanos(), detail.slices().stream().mapToLong(s -> s.durationNanos()).sum());
            long execNanos = detail.operations().stream()
                    .filter(o -> "JDBC_EXECUTE".equals(o.category()))
                    .mapToLong(o -> o.durationNanos()).sum();
            assertTrue(execNanos >= Duration.ofMillis(200).toNanos(),
                    "JDBC_EXECUTE duration must retain full observed wait without subtracting lock estimate");
        }
    }

    @Test
    void marksExternalUninstrumentedBlockerAsUnmatched() throws Exception {
        ensureLockTestRow(9002);
        Path eventsPath = temp.resolve("lock-external-blocker.jsonl");
        Path dbPath = temp.resolve("lock-external-blocker.db");
        CaptureConfig config = new CaptureConfig("innodb-lock-ext", List.of("phase3"), 2048, DRAIN,
                Duration.ofMillis(50), 128, SqlFingerprintMode.NORMALIZED, "scree-lock-ext", 1, 30);

        String captureId;
        long externalConnId;
        try (HikariDataSource pool = createPoolWithSize(1, 5_000L);
             CaptureSession session = CaptureSession.open(eventsPath, config);
             MySqlLockPoller poller = new MySqlLockPoller(session,
                     () -> DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword()), 30);
             ExecutorService exec = Executors.newFixedThreadPool(2)) {
            captureId = session.captureId();
            InstrumentedDataSource ds = new InstrumentedDataSource(pool, pool.getPoolName(), session);
            poller.start();

            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch waiterReady = new CountDownLatch(1);

            Future<Long> externalBlocker = exec.submit(() -> {
                try (Connection raw = applicationConnection()) {
                    raw.setAutoCommit(false);
                    long cid = raw.unwrap(JdbcConnection.class).getId();
                    try (PreparedStatement ps = raw.prepareStatement("SELECT entry_value FROM entries WHERE id = ? FOR UPDATE")) {
                        ps.setInt(1, 9002);
                        try (ResultSet rs = ps.executeQuery()) {
                            assertTrue(rs.next());
                        }
                    }
                    locked.countDown();
                    assertTrue(waiterReady.await(5, TimeUnit.SECONDS));
                    Thread.sleep(450);
                    raw.commit();
                    return cid;
                }
            });

            Future<Void> waiter = exec.submit(() -> {
                assertTrue(locked.await(5, TimeUnit.SECONDS));
                try (Connection conn = ds.getConnection()) {
                    conn.setAutoCommit(false);
                    waiterReady.countDown();
                    try (PreparedStatement ps = conn.prepareStatement("UPDATE entries SET entry_value = ? WHERE id = ?")) {
                        ps.setString(1, "updated-ext");
                        ps.setInt(2, 9002);
                        assertEquals(1, ps.executeUpdate());
                    }
                    conn.commit();
                }
                return null;
            });

            externalConnId = externalBlocker.get(15, TimeUnit.SECONDS);
            waiter.get(15, TimeUnit.SECONDS);
            poller.close();
        }

        try (SqliteCaptureStore store = new SqliteCaptureStore(dbPath)) {
            store.initialize();
            try (JsonlTailIngester ingester = new JsonlTailIngester(captureId, eventsPath, store, null, null)) {
                assertTrue(ingester.pollOnce());
            }
            var locks = store.findLocks(captureId).orElseThrow();
            assertFalse(locks.edges().isEmpty());
            var edge = locks.edges().getFirst();
            assertEquals("MATCHED", edge.waiterMappingStatus());
            assertEquals("UNMATCHED", edge.blockerMappingStatus());
            assertTrue(locks.nodes().stream()
                    .anyMatch(n -> "EXTERNAL_SESSION".equals(n.kind()) && n.mysqlConnectionId() == externalConnId));
        }
    }

    @Test
    void isolatesLockPollerFailuresFromApplicationJdbc() throws Exception {
        ensureLockTestRow(9001);
        Path eventsPath = temp.resolve("lock-poller-fail.jsonl");
        CaptureConfig config = new CaptureConfig("lock-fail", List.of("phase3"), 512, DRAIN,
                Duration.ofMillis(50), 64, SqlFingerprintMode.NORMALIZED, "scree-fail", 1, 30);

        try (HikariDataSource pool = createPoolWithSize(1, 2_000L);
             CaptureSession session = CaptureSession.open(eventsPath, config);
             MySqlLockPoller poller = new MySqlLockPoller(session, () -> {
                 throw new SQLException("SELECT command denied to user", "42000", 1142);
             }, 30)) {
            poller.pollOnce();
            InstrumentedDataSource ds = new InstrumentedDataSource(pool, pool.getPoolName(), session);
            try (Connection conn = ds.getConnection()) {
                assertEquals(1L, queryLong(conn, "SELECT 1"));
            }
            poller.close();
        }
        List<JsonNode> events = completeEvents(eventsPath);
        JsonNode sample = one(events, "LOCK_POLL_SAMPLE");
        assertEquals("FAILURE", sample.path("outcome").asString());
        assertEquals("42000", sample.path("error").path("sqlState").asString());
        assertEquals(1142, sample.path("error").path("vendorCode").asInt());
        assertFalse(Files.readString(eventsPath).contains("denied to user"));
        assertEquals("SUCCESS", one(events, "JDBC_EXECUTE").path("outcome").asString());
    }

    @Test
    void starterAutoInstrumentsJpaOsivOnVsOffAndHibernateFlushAgainstMysql() throws Exception {
        // 1. OSIV ON: single lease extends across post-commit delay and lazy SELECT with null txId
        Path osivOnDir = temp.resolve("mysql-osiv-on");
        try (ConfigurableApplicationContext app = startDynamicAppWithOsiv(osivOnDir, true, 1)) {
            DataSource ds = app.getBean(DataSource.class);
            assertInstanceOf(InstrumentedDataSource.class, ds);

            HttpResponse<String> s1 = postJson(app, "/internal/scree/captures/start",
                    "{\"label\":\"mysql-osiv-on\",\"sqlFingerprintMode\":\"NORMALIZED\"}");
            assertEquals(202, s1.statusCode());
            Path eventsOn = Path.of(JSON.readTree(s1.body()).path("eventsPath").asString());

            HttpResponse<String> resp = request(app, "/jpa/orders/1/osiv-lazy?delayMs=45", null);
            assertEquals(200, resp.statusCode(), resp.body());
            assertEquals("2", resp.body());

            HttpResponse<String> stopOn = postJson(app, "/internal/scree/captures/stop", "");
            assertEquals(200, stopOn.statusCode());
            assertEquals("COMPLETE", JSON.readTree(stopOn.body()).path("completeness").asString());

            AnalyzedCapture analyzedOn = CaptureAnalyzer.analyzeFile(eventsOn);
            assertTrue(analyzedOn.transactions().stream().allMatch(t -> "JPA".equals(t.managerType())));
            AnalyzedCapture.ConnectionLeaseRecord leaseOn = analyzedOn.leases().getFirst();
            assertTrue(leaseOn.osivExtended(), "OSIV ON must mark lease extended after commit on MySQL");
            assertTrue(analyzedOn.jdbcOperations().stream()
                    .anyMatch(op -> op.leaseId() == leaseOn.leaseId()
                            && "JDBC_EXECUTE".equals(op.category())
                            && op.transactionId() == null),
                    "Expected lazy SELECT with null transactionId after commit");
            assertEquals(leaseOn.durationNanos(),
                    analyzedOn.timeSlices().stream()
                            .filter(s -> s.leaseId() == leaseOn.leaseId())
                            .mapToLong(AnalyzedCapture.LeaseTimeSliceRecord::durationNanos)
                            .sum());
        }

        // 2. OSIV OFF: fetch-join releases before delay, dirty-check flush emits UPDATE, N+1 repeats SELECT
        Path osivOffDir = temp.resolve("mysql-osiv-off");
        try (ConfigurableApplicationContext app = startDynamicAppWithOsiv(osivOffDir, false, 1)) {
            HttpResponse<String> sFetch = postJson(app, "/internal/scree/captures/start",
                    "{\"label\":\"mysql-osiv-off-fetch\",\"sqlFingerprintMode\":\"NORMALIZED\"}");
            assertEquals(202, sFetch.statusCode());
            Path fetchEvents = Path.of(JSON.readTree(sFetch.body()).path("eventsPath").asString());

            HttpResponse<String> fetchResp = request(app, "/jpa/orders/1/fetch-join?delayMs=50", null);
            assertEquals(200, fetchResp.statusCode(), fetchResp.body());
            assertEquals("2", fetchResp.body());
            assertEquals("COMPLETE", JSON.readTree(postJson(app, "/internal/scree/captures/stop", "").body())
                    .path("completeness").asString());

            AnalyzedCapture fetchAnalyzed = CaptureAnalyzer.analyzeFile(fetchEvents);
            AnalyzedCapture.ConnectionLeaseRecord fetchLease = fetchAnalyzed.leases().getFirst();
            assertFalse(fetchLease.osivExtended());
            AnalyzedCapture.HttpRequestRecord fetchReq = fetchAnalyzed.requests().getFirst();
            long postLeaseGapNanos = fetchReq.endOffsetNanos() - fetchLease.endOffsetNanos();
            assertTrue(postLeaseGapNanos >= Duration.ofMillis(40).toNanos(),
                    "OSIV OFF lease must close before 50ms post-tx controller delay (gap=" + postLeaseGapNanos + "ns)");

            // Dirty-check flush UPDATE
            HttpResponse<String> sFlush = postJson(app, "/internal/scree/captures/start",
                    "{\"label\":\"mysql-dirty-flush\",\"sqlFingerprintMode\":\"NORMALIZED\"}");
            assertEquals(202, sFlush.statusCode());
            Path flushEvents = Path.of(JSON.readTree(sFlush.body()).path("eventsPath").asString());
            assertEquals(200, request(app, "/jpa/orders/2/status", "SHIPPED").statusCode());
            assertEquals("COMPLETE", JSON.readTree(postJson(app, "/internal/scree/captures/stop", "").body())
                    .path("completeness").asString());
            AnalyzedCapture flushAnalyzed = CaptureAnalyzer.analyzeFile(flushEvents);
            assertTrue(flushAnalyzed.jdbcOperations().stream()
                    .anyMatch(op -> "JDBC_EXECUTE".equals(op.category()) && "UPDATE".equals(op.sqlKind())));

            // N+1 detection on seeded 3 orders
            HttpResponse<String> sN1 = postJson(app, "/internal/scree/captures/start",
                    "{\"label\":\"mysql-n-plus-one\",\"sqlFingerprintMode\":\"NORMALIZED\"}");
            assertEquals(202, sN1.statusCode());
            Path n1Events = Path.of(JSON.readTree(sN1.body()).path("eventsPath").asString());
            HttpResponse<String> n1Resp = request(app, "/jpa/orders/n-plus-one", null);
            assertEquals(200, n1Resp.statusCode(), n1Resp.body());
            assertEquals("4", n1Resp.body());
            assertEquals("COMPLETE", JSON.readTree(postJson(app, "/internal/scree/captures/stop", "").body())
                    .path("completeness").asString());
            AnalyzedCapture n1Analyzed = CaptureAnalyzer.analyzeFile(n1Events, 3);
            assertTrue(n1Analyzed.overview().nPlusOneSuspectedLeases() >= 1,
                    "Expected N+1 hotspot detection for 3 repeated lazy item selects");
        }
    }

    @Test
    void starterPreservesRequiresNewTransactionBoundariesOnMysql() throws Exception {
        Path capturesDir = temp.resolve("mysql-requires-new");
        try (ConfigurableApplicationContext app = startDynamicAppWithOsiv(capturesDir, false, 2)) {
            HttpResponse<String> start = postJson(app, "/internal/scree/captures/start",
                    "{\"label\":\"mysql-requires-new\",\"sqlFingerprintMode\":\"NORMALIZED\"}");
            assertEquals(202, start.statusCode());
            Path eventsPath = Path.of(JSON.readTree(start.body()).path("eventsPath").asString());

            HttpResponse<String> resp = request(app, "/jpa/orders/3/requires-new", "AUDITED");
            assertEquals(200, resp.statusCode(), resp.body());

            HttpResponse<String> stop = postJson(app, "/internal/scree/captures/stop", "");
            assertEquals(200, stop.statusCode());
            assertEquals("COMPLETE", JSON.readTree(stop.body()).path("completeness").asString());

            AnalyzedCapture analyzed = CaptureAnalyzer.analyzeFile(eventsPath);
            assertEquals(2, analyzed.transactions().size(), "REQUIRES_NEW must record 2 JPA transactions");
            assertEquals(2, analyzed.leases().size(), "REQUIRES_NEW must acquire 2 physical leases");
            assertTrue(analyzed.transactions().stream().allMatch(t -> "JPA".equals(t.managerType())));
            assertTrue(analyzed.transactions().stream().allMatch(t -> "COMMITTED".equals(t.outcome())));

            long outerTxId = analyzed.transactions().getFirst().transactionId();
            assertTrue(analyzed.jdbcOperations().stream()
                    .anyMatch(op -> "UPDATE".equals(op.sqlKind())
                            && Long.valueOf(outerTxId).equals(op.transactionId())),
                    "Outer UPDATE after inner REQUIRES_NEW commit must keep outer transactionId");
        }
    }

    private static ConfigurableApplicationContext startDynamicAppWithOsiv(Path capturesDir, boolean osiv, int poolSize) {
        // Use command-line args so they override application.properties defaults
        // (SpringApplicationBuilder.properties() sets lowest-precedence defaultProperties).
        String[] args = {
                "--server.port=0",
                "--server.address=127.0.0.1",
                "--server.tomcat.threads.max=2",
                "--server.tomcat.threads.min-spare=1",
                "--spring.main.banner-mode=off",
                "--spring.sql.init.mode=always",
                "--spring.datasource.url=" + MYSQL.getJdbcUrl(),
                "--spring.datasource.username=" + MYSQL.getUsername(),
                "--spring.datasource.password=" + MYSQL.getPassword(),
                "--spring.datasource.hikari.maximum-pool-size=" + poolSize,
                "--spring.jpa.open-in-view=" + osiv,
                "--scree.control.enabled=true",
                "--scree.captures.dir=" + capturesDir
        };
        return new SpringApplicationBuilder(TestbedApplication.class).run(args);
    }

    private static void ensureLockTestRow(int id) throws SQLException {
        try (Connection conn = applicationConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS entries (id INT PRIMARY KEY, entry_value VARCHAR(100) NOT NULL)");
            try (PreparedStatement ps = conn.prepareStatement("INSERT IGNORE INTO entries (id, entry_value) VALUES (?, 'lock-seed')")) {
                ps.setInt(1, id);
                ps.executeUpdate();
            }
        }
    }

    private static HikariDataSource createPoolWithSize(int size, long timeoutMs) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("scree-lock-test");
        config.setJdbcUrl(MYSQL.getJdbcUrl());
        config.setUsername(MYSQL.getUsername());
        config.setPassword(MYSQL.getPassword());
        config.setMaximumPoolSize(size);
        config.setConnectionTimeout(timeoutMs);
        return new HikariDataSource(config);
    }

    private static ServerTraffic traffic(Connection observer, long id) throws SQLException {
        long commands = queryLong(observer, "SELECT COUNT(*) FROM mysql.general_log WHERE thread_id = " + id);
        String sql = """
                SELECT s.SUM_NUMBER_OF_BYTES_READ, s.SUM_NUMBER_OF_BYTES_WRITE
                FROM performance_schema.socket_summary_by_instance s
                JOIN performance_schema.socket_instances i USING (OBJECT_INSTANCE_BEGIN)
                JOIN performance_schema.threads t USING (THREAD_ID)
                WHERE i.EVENT_NAME = 'wait/io/socket/sql/client_connection' AND t.PROCESSLIST_ID = ?
                """;
        try (PreparedStatement statement = observer.prepareStatement(sql)) {
            statement.setLong(1, id);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next(), "server socket must be instrumented for the held MySQL session");
                return new ServerTraffic(commands, result.getLong(1), result.getLong(2));
            }
        }
    }

    private static ConfigurableApplicationContext startApp(Path capturePath) {
        List<String> properties = new ArrayList<>(List.of(
                "server.port=0", "server.address=127.0.0.1", "server.tomcat.threads.max=1",
                "server.tomcat.threads.min-spare=1", "spring.main.banner-mode=off", "spring.sql.init.mode=always",
                "spring.datasource.url=" + MYSQL.getJdbcUrl(), "spring.datasource.username=" + MYSQL.getUsername(),
                "spring.datasource.password=" + MYSQL.getPassword()));
        if (capturePath != null) {
            properties.add("scree.capture.path=" + capturePath);
        }
        return new SpringApplicationBuilder(TestbedApplication.class).properties(properties.toArray(String[]::new)).run();
    }

    private static ConfigurableApplicationContext startDynamicApp(Path capturesDir) {
        List<String> properties = List.of(
                "server.port=0", "server.address=127.0.0.1", "server.tomcat.threads.max=1",
                "server.tomcat.threads.min-spare=1", "spring.main.banner-mode=off", "spring.sql.init.mode=always",
                "spring.datasource.url=" + MYSQL.getJdbcUrl(), "spring.datasource.username=" + MYSQL.getUsername(),
                "spring.datasource.password=" + MYSQL.getPassword(),
                "scree.control.enabled=true",
                "scree.captures.dir=" + capturesDir);
        return new SpringApplicationBuilder(TestbedApplication.class).properties(properties.toArray(String[]::new)).run();
    }

    private static HttpResponse<String> request(ConfigurableApplicationContext app, String route, String body)
            throws IOException, InterruptedException {
        String port = app.getEnvironment().getRequiredProperty("local.server.port");
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + route))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer private-authorization");
        if (body != null) {
            request.header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(ConfigurableApplicationContext app, String route, String json)
            throws IOException, InterruptedException {
        String port = app.getEnvironment().getRequiredProperty("local.server.port");
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + route))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HikariDataSource createPool() {
        HikariConfig config = new HikariConfig();
        config.setPoolName("scree-reuse");
        config.setJdbcUrl(MYSQL.getJdbcUrl());
        config.setUsername(MYSQL.getUsername());
        config.setPassword(MYSQL.getPassword());
        config.setMaximumPoolSize(1);
        config.setConnectionTimeout(300);
        return new HikariDataSource(config);
    }

    private static Connection applicationConnection() throws SQLException {
        return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getLong(1);
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getString(1);
        }
    }

    private static List<JsonNode> completeEvents(Path file) throws IOException {
        List<JsonNode> events = Files.readAllLines(file).stream().map(JSON::readTree).toList();
        JsonNode start = events.getFirst();
        JsonNode end = events.getLast();
        assertEquals("CAPTURE_START", start.path("type").asString());
        assertEquals("CAPTURE_END", end.path("type").asString());
        assertEquals("COMPLETE", end.path("status").asString());
        assertEquals(events.size() - 2, end.path("written").asInt());
        assertEquals(events.size(), events.stream().map(e -> e.path("eventId")).distinct().count());
        for (JsonNode event : events) {
            assertEquals(start.path("captureId"), event.path("captureId"));
            assertEquals(2, event.path("schemaVersion").asInt());
            long begin = event.path("startOffsetNanos").asLong();
            long finish = event.path("endOffsetNanos").asLong();
            assertTrue(begin >= 0 && finish >= begin);
            assertEquals(finish - begin, event.path("durationNanos").asLong());
        }
        return events;
    }

    private static void assertTransaction(List<JsonNode> events, JsonNode request, String terminal) {
        List<JsonNode> scoped = forRequest(events, request);
        JsonNode beforeBegin = phase(scoped, "BEFORE_BEGIN");
        JsonNode acquired = one(scoped, "LEASE_ACQUIRE");
        JsonNode afterBegin = phase(scoped, "AFTER_BEGIN");
        JsonNode executed = one(scoped, "JDBC_EXECUTE");
        JsonNode beforeEnd = phase(scoped, "BEFORE_" + terminal);
        JsonNode jdbcEnd = one(scoped, "JDBC_" + terminal);
        JsonNode afterEnd = phase(scoped, "AFTER_" + terminal);
        JsonNode released = one(scoped, "LEASE_RELEASE");
        assertOrder(beforeBegin, acquired, afterBegin, executed, beforeEnd, jdbcEnd, afterEnd, released);
        assertTrue(request.path("startOffsetNanos").asLong() <= beforeBegin.path("startOffsetNanos").asLong());
        assertTrue(released.path("endOffsetNanos").asLong() <= request.path("endOffsetNanos").asLong());
        for (JsonNode event : List.of(acquired, afterBegin, executed, beforeEnd, jdbcEnd, afterEnd)) {
            assertEquals(beforeBegin.path("transactionId"), event.path("transactionId"));
        }
        for (JsonNode event : List.of(executed, jdbcEnd, released)) {
            assertEquals(acquired.path("leaseId"), event.path("leaseId"));
        }
        assertEquals(beforeBegin.path("transactionId"), released.path("acquiredTransactionId"));
        assertEquals(request.path("requestId"), released.path("acquiredRequestId"));
        assertFalse(released.has("transactionId"));
    }

    private static void assertOrder(JsonNode... events) {
        for (int i = 1; i < events.length; i++) {
            JsonNode previous = events[i - 1];
            JsonNode next = events[i];
            assertTrue(previous.path("endOffsetNanos").asLong() <= next.path("startOffsetNanos").asLong(),
                    () -> previous.path("type") + " should precede " + next.path("type"));
        }
    }

    private static List<JsonNode> forRequest(List<JsonNode> events, JsonNode request) {
        return events.stream().filter(e -> request.path("requestId").equals(e.path("requestId"))).toList();
    }

    private static JsonNode requestEvent(List<JsonNode> events, String method, String route) {
        return ofType(events, "HTTP_REQUEST").stream()
                .filter(e -> method.equals(e.path("httpMethod").asString()) && route.equals(e.path("route").asString()))
                .findFirst().orElseThrow();
    }

    private static JsonNode phase(List<JsonNode> events, String phase) {
        return ofType(events, "TX_BOUNDARY").stream().filter(e -> phase.equals(e.path("phase").asString()))
                .findFirst().orElseThrow();
    }

    private static List<JsonNode> ofType(List<JsonNode> events, String type) {
        return events.stream().filter(e -> type.equals(e.path("type").asString())).toList();
    }

    private static JsonNode one(List<JsonNode> events, String type) {
        List<JsonNode> found = ofType(events, type);
        assertEquals(1, found.size(), type);
        return found.getFirst();
    }

    private record ServerTraffic(long loggedCommands, long bytesRead, long bytesWritten) {}
}
