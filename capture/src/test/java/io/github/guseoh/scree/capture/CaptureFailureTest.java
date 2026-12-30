package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.NormalizedSql;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import io.github.guseoh.scree.core.sql.SqlNormalizer;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.AbstractDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CaptureFailureTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Duration DRAIN = Duration.ofSeconds(3);

    @Test
    @org.junit.jupiter.api.parallel.ResourceLock(org.junit.jupiter.api.parallel.Resources.SYSTEM_PROPERTIES)
    void samplesSuccessfulLeasesIndependentlyPerCapture() {
        String key = "scree.callSiteSampleEvery";
        String previous = System.setProperty(key, "3");
        try (var first = new CaptureSession(new StringWriter(), 16, DRAIN);
             var second = new CaptureSession(new StringWriter(), 16, DRAIN)) {
            assertFalse(first.sampleCallSite(false));
            assertTrue(first.sampleCallSite(true));
            assertFalse(first.sampleCallSite(true));
            assertFalse(first.sampleCallSite(true));
            assertTrue(first.sampleCallSite(true));
            assertTrue(second.sampleCallSite(true));
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
    }

    @Test
    void unresolvedErrorIsWrittenOnceWithUnknownStatusOnClose() {
        var output = new StringWriter();
        var capture = new CaptureSession(output, 16, DRAIN);
        var call = capture.begin();
        var event = new io.github.guseoh.scree.core.event.HttpRequestEvent(
                2, capture.captureId(), capture.nextEventId(), "HTTP_REQUEST",
                call.start(), call.start(), 0, call.threadId(), 1L, null, "GET", "/orders",
                0, "FAILURE", null);
        capture.deferHttp(call, event);
        capture.close();
        capture.finishHttp(call, 500, null);
        var requests = events(output).stream().filter(e -> type(e, "HTTP_REQUEST")).toList();
        assertEquals(1, requests.size());
        assertEquals(0, requests.getFirst().path("httpStatus").asInt());
        assertEquals("COMPLETE", events(output).getLast().path("status").asString());
    }

    @Test
    void releaseFailureKeepsTheLeaseOpenUntilTheDelegateSucceeds() throws SQLException {
        StringWriter output = new StringWriter();
        SQLException original = new SQLException("sensitive-close-error", "HY000", 42);
        AtomicInteger closes = new AtomicInteger();
        try (CaptureSession capture = new CaptureSession(output, 32, DRAIN)) {
            Connection lease = new InstrumentedDataSource(delegate(closes, original), "test", capture).getConnection();
            assertTrue(lease.isWrapperFor(Connection.class));
            assertSame(lease, lease.unwrap(Connection.class));
            assertSame(original, assertThrows(SQLException.class, lease::close));
            assertEquals(1, capture.summary().openLeases());
            lease.close();
            lease.close();
            assertEquals(0, capture.summary().openLeases());
        }
        assertEquals(3, closes.get());
        List<JsonNode> events = events(output);
        JsonNode acquired = events.stream().filter(e -> type(e, "LEASE_ACQUIRE")).findFirst().orElseThrow();
        assertEquals("UNAVAILABLE", acquired.path("mysqlSessionStatus").asString());
        assertFalse(acquired.has("mysqlConnectionId"));
        List<JsonNode> releases = events.stream().filter(e -> type(e, "LEASE_RELEASE")).toList();
        assertEquals(2, releases.size());
        assertEquals("FAILURE", releases.getFirst().path("outcome").asString());
        assertEquals("HY000", releases.getFirst().path("error").path("sqlState").asString());
        assertEquals(42, releases.getFirst().path("error").path("vendorCode").asInt());
        assertEquals("SUCCESS", releases.getLast().path("outcome").asString());
        assertTrue(releases.stream().allMatch(e -> e.path("leaseId").equals(acquired.path("leaseId"))));
        assertFalse(output.toString().contains("sensitive-close-error"));
    }

    @Test
    void saturatedQueueDropsEventsWithoutDelayingJdbcAndMarksTheFileIncomplete() throws Exception {
        StringWriter output = new StringWriter();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        AtomicInteger closes = new AtomicInteger();
        try (CaptureSession capture = new CaptureSession(blockingWriter(output, entered, unblock), 1, DRAIN)) {
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                InstrumentedDataSource dataSource = new InstrumentedDataSource(delegate(closes, null), "test", capture);
                assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                    try (Connection lease = dataSource.getConnection()) {
                        lease.commit();
                    }
                });
                assertEquals(2, capture.summary().dropped());
                assertEquals(1, closes.get());
            } finally {
                unblock.countDown();
            }
        }
        JsonNode end = events(output).getLast();
        assertEquals("CAPTURE_END", end.path("type").asString());
        assertEquals("INCOMPLETE", end.path("status").asString());
        assertEquals(3, end.path("observed").asInt());
        assertEquals(1, end.path("written").asInt());
        assertEquals(2, end.path("dropped").asInt());
        assertEquals(0, end.path("unwritten").asInt());
        assertEquals(0, end.path("openLeases").asInt());
    }

    @Test
    void writerFailureIsVisibleWhenTheFooterCannotBeWritten() throws Exception {
        Writer failed = new Writer() {
            @Override
            public void write(char[] chars, int offset, int length) throws IOException {
                throw new IOException("sensitive-disk-error");
            }

            @Override public void flush() {}
            @Override public void close() {}
        };
        CaptureSession capture = new CaptureSession(failed, 4, DRAIN);
        AtomicInteger closes = new AtomicInteger();
        try (capture; Connection ignored = new InstrumentedDataSource(delegate(closes, null), "test", capture)
                .getConnection()) {
            ignored.commit();
        }
        assertEquals(1, closes.get());
        assertTrue(capture.summary().writerFailed());
        assertFalse(capture.summary().complete());
    }

    @Test
    void closingWithAnOpenLeaseDoesNotClaimCompleteness() throws SQLException {
        StringWriter output = new StringWriter();
        CaptureSession capture = new CaptureSession(output, 4, DRAIN);
        AtomicInteger closes = new AtomicInteger();
        try (Connection lease = new InstrumentedDataSource(delegate(closes, null), "test", capture).getConnection()) {
            capture.close();
            assertFalse(capture.summary().complete());
            assertEquals(1, capture.summary().openLeases());
            assertEquals("INCOMPLETE", events(output).getLast().path("status").asString());
        }
        assertEquals(1, closes.get());
    }

    @Test
    void shutdownBoundsTheTimeSpentWaitingForItsWriter() throws Exception {
        StringWriter output = new StringWriter();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        CaptureSession capture = new CaptureSession(
                blockingWriter(output, entered, unblock), 4, Duration.ofMillis(100));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertTimeoutPreemptively(Duration.ofSeconds(2), capture::close);
            assertTrue(capture.summary().drainTimedOut());
            assertFalse(capture.summary().complete());
        } finally {
            unblock.countDown();
            capture.close();
        }
    }

    @Test
    void longTemplatesAreWrittenInFullOnceAndAgainAfterADrop() throws Exception {
        String head = "SELECT " + "p.column_name, ".repeat(80) + "p.id FROM products p ORDER BY ";
        NormalizedSql byPrice = SqlNormalizer.normalize(head + "p.price", SqlFingerprintMode.NORMALIZED).orElseThrow();
        NormalizedSql byDate = SqlNormalizer.normalize(head + "p.created_at", SqlFingerprintMode.NORMALIZED).orElseThrow();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        try (CaptureSession capture = new CaptureSession(blockingWriter(new StringWriter(), entered, unblock), 1, DRAIN)) {
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertEquals(byPrice.template(), capture.templateFor(byPrice));
                assertEquals(CaptureSession.REPEATED_TEMPLATE_LENGTH, capture.templateFor(byPrice).length());
                assertEquals(byDate.template(), capture.templateFor(byDate));

                recordExecute(capture, byDate); // fills the one-slot queue
                recordExecute(capture, byPrice); // dropped
                assertEquals(1, capture.summary().dropped());
                assertEquals(byPrice.template(), capture.templateFor(byPrice));
                assertEquals(CaptureSession.REPEATED_TEMPLATE_LENGTH, capture.templateFor(byDate).length());
            } finally {
                unblock.countDown();
            }
        }
    }

    private static void recordExecute(CaptureSession capture, NormalizedSql sql) {
        CaptureSession.Observation call = capture.begin();
        long end = capture.now();
        capture.record(call, new JdbcExecuteEvent(
                ScreeEvent.SCHEMA_VERSION, capture.captureId(), capture.nextEventId(), "JDBC_EXECUTE",
                call.start(), end, end - call.start(), call.threadId(), null, null, "test", 1L, "executeQuery",
                null, null, sql.fingerprint(), sql.template(), "SELECT", "SUCCESS", null), 0);
    }

    private static boolean type(JsonNode event, String type) {
        return type.equals(event.path("type").asString());
    }

    private static List<JsonNode> events(StringWriter output) {
        return output.toString().lines().map(JSON::readTree).toList();
    }

    private static Writer blockingWriter(StringWriter output, CountDownLatch entered, CountDownLatch unblock) {
        return new Writer() {
            @Override
            public void write(char[] chars, int offset, int length) throws IOException {
                entered.countDown();
                try {
                    unblock.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
                output.write(chars, offset, length);
            }

            @Override public void flush() {}
            @Override public void close() {}
        };
    }

    private static AbstractDataSource delegate(AtomicInteger closes, SQLException closeFailure) {
        return new AbstractDataSource() {
            @Override
            public Connection getConnection() {
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                        new Class<?>[]{Connection.class}, (proxy, method, args) -> switch (method.getName()) {
                            case "unwrap" -> throw new SQLException("unsupported");
                            case "close" -> {
                                if (closes.incrementAndGet() == 1 && closeFailure != null) {
                                    throw closeFailure;
                                }
                                yield null;
                            }
                            case "commit" -> null;
                            default -> throw new UnsupportedOperationException(method.getName());
                        });
            }

            @Override
            public Connection getConnection(String user, String password) {
                return getConnection();
            }
        };
    }
}
