package io.github.guseoh.scree.capture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PostgresLockPollerTest {

    @Test
    void pollsPostgresLockWaitsAndIsolatesFailures(@TempDir Path tempDir) throws Exception {
        Path eventsPath = tempDir.resolve("pg-locks.jsonl");
        try (CaptureSession session = CaptureSession.open(eventsPath, 256, Duration.ofSeconds(2))) {
            AtomicInteger callCount = new AtomicInteger();
            MySqlLockPoller.MonitorConnectionFactory factory = () -> {
                if (callCount.incrementAndGet() == 1) {
                    return stubConnectionWithSingleWaitRow();
                }
                throw new SQLException("simulated pg monitor outage");
            };

            try (PostgresLockPoller poller = new PostgresLockPoller(session, factory, 50)) {
                int count = poller.pollOnce();
                assertEquals(1, count);
            }
            try (PostgresLockPoller failingPoller = new PostgresLockPoller(session, () -> {
                throw new SQLException("simulated pg failure");
            }, 50)) {
                assertEquals(0, failingPoller.pollOnce());
            }
        }

        String jsonl = Files.readString(eventsPath);
        assertTrue(jsonl.contains("\"type\":\"LOCK_POLL_SAMPLE\""));
        assertTrue(jsonl.contains("\"waitRowCount\":1"));
        assertTrue(jsonl.contains("\"type\":\"LOCK_WAIT_OBSERVED\""));
        assertTrue(jsonl.contains("\"waiterConnId\":5002"));
        assertTrue(jsonl.contains("\"blockerConnId\":5001"));
        assertTrue(jsonl.contains("\"lockTable\":\"inventory\""));
        assertTrue(jsonl.contains("\"lockMode\":\"ShareLock\""));
        assertTrue(jsonl.contains("\"outcome\":\"FAILURE\""));
    }

    @Test
    void resolvesPostgresBackendPidViaDbSessionIdResolver() {
        interface FakePgConn extends Connection {
            int getBackendPID();
        }
        Connection fakePg = (Connection) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{FakePgConn.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getBackendPID" -> 4321;
                    case "isWrapperFor" -> false;
                    case "unwrap" -> throw new SQLException("not supported");
                    default -> null;
                });

        assertEquals(OptionalLong.of(4321L), DbSessionIdResolver.read(fakePg));
    }

    private static Connection stubConnectionWithSingleWaitRow() {
        AtomicInteger rowIdx = new AtomicInteger(0);
        ResultSet rs = (ResultSet) Proxy.newProxyInstance(
                PostgresLockPollerTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "next" -> rowIdx.incrementAndGet() == 1;
                    case "wasNull" -> false;
                    case "getLong" -> switch ((String) args[0]) {
                        case "waiter_conn_id", "waiter_thread_id" -> 5002L;
                        case "blocker_conn_id", "blocker_thread_id" -> 5001L;
                        default -> 0L;
                    };
                    case "getString" -> switch ((String) args[0]) {
                        case "waiter_trx_id" -> "3/102";
                        case "blocker_trx_id" -> "3/101";
                        case "lock_schema" -> "public";
                        case "lock_table" -> "inventory";
                        case "lock_index" -> null;
                        case "lock_type" -> "transactionid";
                        case "lock_mode" -> "ShareLock";
                        case "lock_status" -> "WAITING";
                        default -> null;
                    };
                    case "close" -> null;
                    default -> null;
                });

        PreparedStatement ps = (PreparedStatement) Proxy.newProxyInstance(
                PostgresLockPollerTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "executeQuery" -> rs;
                    case "setQueryTimeout", "close", "cancel" -> null;
                    default -> null;
                });

        return (Connection) Proxy.newProxyInstance(
                PostgresLockPollerTest.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isClosed" -> false;
                    case "prepareStatement" -> ps;
                    case "setAutoCommit", "setReadOnly", "close" -> null;
                    default -> null;
                });
    }
}
