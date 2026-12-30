package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.NormalizedSql;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Breaks the measurement code at every point it is entered during one realistic request and checks that the
 * application still sees exactly the results, exceptions and connection returns it would see without Scree.
 */
class MeasurementFaultIsolationTest {
    private static final Duration DRAIN = Duration.ofSeconds(3);
    private static final SQLException APP_FAILURE = new SQLException("duplicate", "23000", 1062);

    @Test
    void anyMeasurementFailureLeavesTheApplicationUntouchedAndIsCounted() throws Exception {
        FaultySession healthy = new FaultySession(new StringWriter(), 0, IllegalStateException::new);
        runWorkload(healthy);
        healthy.close();
        assertTrue(healthy.summary().complete(), () -> healthy.summary().toString());
        int entries = healthy.entries.get();
        assertTrue(entries > 40, "the workload must enter the measurement code many times: " + entries);

        List<Supplier<Throwable>> faults = List.of(IllegalStateException::new, StackOverflowError::new, NoClassDefFoundError::new);
        for (Supplier<Throwable> fault : faults) {
            for (int entry = 1; entry <= entries; entry++) {
                StringWriter output = new StringWriter();
                FaultySession session = new FaultySession(output, entry, fault);
                String where = fault.get().getClass().getSimpleName() + " at entry " + entry;
                assertDoesNotThrow(() -> runWorkload(session), where);
                session.close();
                CaptureSession.Summary summary = session.summary();
                assertEquals(0, summary.inFlight(), where);
                assertEquals(1, summary.observationFailures() + summary.sqlAnalysisFailures(), where);
                if (summary.observationFailures() > 0) {
                    assertFalse(summary.complete(), where);
                }
                JsonNode end = output.toString().lines().map(new JsonMapper()::readTree).toList().getLast();
                assertEquals("CAPTURE_END", end.path("type").asString(), where);
                assertEquals(summary.observationFailures(), end.path("observationFailures").asLong(), where);
                assertEquals(summary.sqlAnalysisFailures(), end.path("sqlAnalysisFailures").asLong(), where);
            }
        }
    }

    @Test
    void anUnavailableSessionSupplierNeverReachesTheApplication() throws Exception {
        runWorkload(() -> {
            throw new IllegalStateException("holder failed");
        });
    }

    @Test
    void anUnexpectedErrorInTransactionTrackingStaysInsideTheCallbacks() {
        CaptureSession broken = new CaptureSession(new StringWriter(), 16, DRAIN) {
            @Override public boolean isAccepting() {
                if (Thread.currentThread().getName().startsWith("scree")) {
                    return super.isAccepting();
                }
                throw new IllegalStateException("tracking failed");
            }
        };
        CaptureTransactionListener listener = new CaptureTransactionListener(() -> broken, "JDBC");
        var transaction = new org.springframework.transaction.support.SimpleTransactionStatus();
        assertDoesNotThrow(() -> {
            listener.beforeBegin(transaction);
            listener.afterBegin(transaction, null);
            listener.beforeCommit(transaction);
            listener.afterCommit(transaction, null);
            listener.beforeRollback(transaction);
            listener.afterRollback(transaction, null);
        });
        assertEquals(1, broken.summary().observationFailures(), "tracking stops at the first failure");
        broken.close();
    }

    private static void runWorkload(CaptureSession session) throws Exception {
        runWorkload(() -> session);
    }

    /** One HTTP request with nested transactions, SQL, a failing statement, a failing acquire and a remote call. */
    private static void runWorkload(Supplier<CaptureSession> session) throws Exception {
        AtomicInteger opened = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        InstrumentedDataSource dataSource = new InstrumentedDataSource(pool(opened, closed), "test", session);
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        manager.addListener(new CaptureTransactionListener(session, "JDBC"));
        TransactionTemplate outer = new TransactionTemplate(manager);
        TransactionTemplate nested = new TransactionTemplate(manager);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        CaptureHttpClientInterceptor http = new CaptureHttpClientInterceptor(session);
        AtomicInteger remoteCalls = new AtomicInteger();

        AtomicInteger status = new AtomicInteger(200);
        new CaptureRequestFilter(session).doFilter(servletRequest(), servletResponse(status), (req, res) -> {
            String result = outer.execute(tx -> {
                nested.executeWithoutResult(ignored -> {
                    try (ClientHttpResponse remote = http.intercept(remoteRequest(), new byte[0],
                            (request, body) -> {
                                remoteCalls.incrementAndGet();
                                return remoteResponse();
                            })) {
                        assertEquals(HttpStatus.ACCEPTED, remote.getStatusCode());
                    } catch (java.io.IOException unexpected) {
                        throw new AssertionError(unexpected);
                    }
                });
                try (Connection connection = dataSource.getConnection();
                     PreparedStatement statement = connection.prepareStatement("UPDATE t SET a = 1")) {
                    assertEquals(7, statement.executeUpdate());
                    assertSame(APP_FAILURE, assertThrows(SQLException.class, statement::executeQuery));
                    assertEquals(0, APP_FAILURE.getSuppressed().length, "measurement must not alter the exception");
                } catch (SQLException unexpected) {
                    throw new AssertionError(unexpected);
                }
                return "done";
            });
            assertEquals("done", result);
            assertThrows(IllegalStateException.class, () -> outer.executeWithoutResult(ignored -> {
                throw new IllegalStateException("application rollback");
            }));
            SQLException refused = assertThrows(SQLException.class, () -> dataSource.getConnection("refused", ""));
            assertEquals("08001", refused.getSQLState());
            status.set(201);
        });
        assertEquals(201, status.get());
        assertEquals(1, remoteCalls.get(), "the remote call runs exactly once");
        assertEquals(4, opened.get());
        assertEquals(opened.get(), closed.get(), "every connection returns to the pool");
    }

    private static HttpServletRequest servletRequest() {
        return proxy(HttpServletRequest.class, method -> switch (method) {
            case "getRequestURI" -> "/orders";
            case "getContextPath" -> "";
            case "getMethod" -> "GET";
            case "getDispatcherType" -> DispatcherType.REQUEST;
            case "isAsyncStarted" -> false;
            case "getAttribute", "setAttribute", "removeAttribute" -> null;
            default -> throw new UnsupportedOperationException(method);
        });
    }

    private static HttpServletResponse servletResponse(AtomicInteger status) {
        return proxy(HttpServletResponse.class, method -> switch (method) {
            case "getStatus" -> status.get();
            default -> throw new UnsupportedOperationException(method);
        });
    }

    private static HttpRequest remoteRequest() {
        return proxy(HttpRequest.class, method -> switch (method) {
            case "getMethod" -> HttpMethod.POST;
            case "getURI" -> URI.create("https://pay.example/v1/charge");
            default -> throw new UnsupportedOperationException(method);
        });
    }

    private static ClientHttpResponse remoteResponse() {
        return proxy(ClientHttpResponse.class, method -> switch (method) {
            case "getStatusCode" -> HttpStatus.ACCEPTED;
            case "close" -> null;
            default -> throw new UnsupportedOperationException(method);
        });
    }

    private static AbstractDataSource pool(AtomicInteger opened, AtomicInteger closed) {
        return new AbstractDataSource() {
            @Override
            public Connection getConnection() {
                opened.incrementAndGet();
                PreparedStatement statement = proxy(PreparedStatement.class, method -> switch (method) {
                    case "executeUpdate" -> 7;
                    case "executeQuery" -> throw APP_FAILURE;
                    case "close" -> null;
                    default -> throw new UnsupportedOperationException(method);
                });
                return proxy(Connection.class, method -> switch (method) {
                    case "close" -> {
                        closed.incrementAndGet();
                        yield null;
                    }
                    case "prepareStatement" -> statement;
                    case "getAutoCommit" -> true;
                    case "isReadOnly" -> false;
                    case "commit", "rollback", "setAutoCommit", "setReadOnly" -> null;
                    case "unwrap" -> throw new SQLException("unsupported");
                    default -> throw new UnsupportedOperationException(method);
                });
            }

            @Override
            public Connection getConnection(String user, String password) throws SQLException {
                throw new SQLException("refused", "08001");
            }
        };
    }

    private static <T> T proxy(Class<T> type, Behavior behavior) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> behavior.call(method.getName())));
    }

    private interface Behavior {
        Object call(String method) throws Throwable;
    }

    /** Throws once, when the measurement code calls into the session for the given time. */
    private static final class FaultySession extends CaptureSession {
        final AtomicInteger entries = new AtomicInteger();
        private final Thread application = Thread.currentThread();
        private final int failAt;
        private final Supplier<Throwable> fault;

        FaultySession(StringWriter output, int failAt, Supplier<Throwable> fault) {
            super(output, 4096, DRAIN);
            this.failAt = failAt;
            this.fault = fault;
        }

        private void enter() {
            if (application != null && Thread.currentThread() == application && entries.incrementAndGet() == failAt) {
                FaultySession.<RuntimeException>sneakyThrow(fault.get());
            }
        }

        @SuppressWarnings("unchecked")
        private static <E extends Throwable> void sneakyThrow(Throwable failure) throws E {
            throw (E) failure;
        }

        @Override long id() {
            enter();
            return super.id();
        }

        @Override long nextEventId() {
            enter();
            return super.nextEventId();
        }

        @Override String templateFor(NormalizedSql sql) {
            enter();
            return super.templateFor(sql);
        }

        @Override public io.github.guseoh.scree.core.event.SqlFingerprintMode sqlFingerprintMode() {
            enter();
            return super.sqlFingerprintMode();
        }

        @Override public String captureId() {
            if (isAccepting()) {
                enter();
            }
            return super.captureId();
        }

        @Override long now() {
            // close() seals the session on this thread; that is not an application call.
            if (isAccepting()) {
                enter();
            }
            return super.now();
        }
    }
}
