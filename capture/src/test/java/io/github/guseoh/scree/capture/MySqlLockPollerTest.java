package io.github.guseoh.scree.capture;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MySqlLockPollerTest {
    private static final JsonMapper JSON = new JsonMapper();

    @Test
    void recordsEmptyAndContendedSamplesAndRecoversFromQueryFailures() throws Exception {
        StringWriter output = new StringWriter();
        AtomicInteger callSeq = new AtomicInteger();
        AtomicInteger closes = new AtomicInteger();
        AtomicBoolean closedFlag = new AtomicBoolean();

        MySqlLockPoller.MonitorConnectionFactory factory = () -> stubConnection(() -> {
            int n = callSeq.incrementAndGet();
            if (n == 2) {
                throw new SQLException("permission denied", "42000", 1142);
            }
            return n == 3 ? 2 : 0; // 1st: 0 rows, 2nd: error, 3rd: 2 lock-wait rows
        }, closes, closedFlag);

        try (CaptureSession session = new CaptureSession(output, 64, Duration.ofSeconds(3));
             MySqlLockPoller poller = new MySqlLockPoller(session, factory, 10)) {
            assertEquals(MySqlLockPoller.MIN_INTERVAL_MS, poller.intervalMs());
            assertEquals(0, poller.pollOnce());
            assertEquals(0, poller.pollOnce()); // fails safely, closes conn
            assertEquals(2, poller.pollOnce()); // reconnects and reads 2 rows
        }

        assertTrue(closes.get() >= 2);
        List<JsonNode> events = output.toString().lines().map(JSON::readTree).toList();
        List<JsonNode> samples = events.stream().filter(e -> "LOCK_POLL_SAMPLE".equals(e.path("type").asString())).toList();
        List<JsonNode> waits = events.stream().filter(e -> "LOCK_WAIT_OBSERVED".equals(e.path("type").asString())).toList();

        assertEquals(3, samples.size());
        assertEquals("SUCCESS", samples.get(0).path("outcome").asString());
        assertEquals(0, samples.get(0).path("waitRowCount").asInt());

        assertEquals("FAILURE", samples.get(1).path("outcome").asString());
        assertEquals("42000", samples.get(1).path("error").path("sqlState").asString());
        assertEquals(1142, samples.get(1).path("error").path("vendorCode").asInt());
        assertFalse(output.toString().contains("permission denied"));

        assertEquals("SUCCESS", samples.get(2).path("outcome").asString());
        assertEquals(2, samples.get(2).path("waitRowCount").asInt());

        assertEquals(2, waits.size());
        assertEquals(42L, waits.get(0).path("waiterConnId").asLong());
        assertEquals(38L, waits.get(0).path("blockerConnId").asLong());
        assertEquals("entries", waits.get(0).path("lockTable").asString());
        assertEquals("COMPLETE", events.getLast().path("status").asString());
    }

    @FunctionalInterface
    private interface RowBehavior {
        int rowCountOrThrow() throws SQLException;
    }

    private static Connection stubConnection(RowBehavior behavior, AtomicInteger closes, AtomicBoolean closedFlag) {
        AtomicBoolean isClosed = new AtomicBoolean();
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isClosed" -> isClosed.get();
                    case "setReadOnly" -> null;
                    case "close" -> {
                        if (isClosed.compareAndSet(false, true)) {
                            closes.incrementAndGet();
                            closedFlag.set(true);
                        }
                        yield null;
                    }
                    case "prepareStatement" -> stubStatement(behavior);
                    default -> null;
                });
    }

    private static PreparedStatement stubStatement(RowBehavior behavior) {
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setQueryTimeout", "close" -> null;
                    case "executeQuery" -> stubResultSet(behavior.rowCountOrThrow());
                    default -> null;
                });
    }

    private static ResultSet stubResultSet(int totalRows) {
        AtomicInteger idx = new AtomicInteger();
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "next" -> idx.incrementAndGet() <= totalRows;
                    case "wasNull" -> false;
                    case "close" -> null;
                    case "getLong" -> switch ((String) args[0]) {
                        case "waiter_conn_id" -> 42L + (idx.get() - 1);
                        case "blocker_conn_id" -> 38L;
                        case "waiter_thread_id" -> 101L;
                        case "blocker_thread_id" -> 102L;
                        default -> 0L;
                    };
                    case "getString" -> switch ((String) args[0]) {
                        case "waiter_trx_id" -> "trx-w";
                        case "blocker_trx_id" -> "trx-b";
                        case "lock_schema" -> "scree";
                        case "lock_table" -> "entries";
                        case "lock_index" -> "PRIMARY";
                        case "lock_type" -> "RECORD";
                        case "lock_mode" -> "X,REC_NOT_GAP";
                        case "lock_status" -> "WAITING";
                        default -> null;
                    };
                    default -> null;
                });
    }
}
