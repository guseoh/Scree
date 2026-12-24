package io.github.guseoh.scree.capture;

import io.github.guseoh.scree.core.event.JdbcCommitEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.JdbcOtherEvent;
import io.github.guseoh.scree.core.event.JdbcRollbackEvent;
import io.github.guseoh.scree.core.event.LeaseReleaseEvent;
import io.github.guseoh.scree.core.event.NormalizedSql;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.sql.SqlNormalizer;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicBoolean;

final class JdbcLease {
    private final Connection delegate;
    private final CaptureSession capture;
    private final String poolName;
    private final long id;
    private final Long acquiredRequestId;
    private final Long acquiredTransactionId;
    private final AtomicBoolean returned = new AtomicBoolean();

    private JdbcLease(Connection delegate, CaptureSession capture, String poolName, long id,
                      CaptureSession.Observation acquired) {
        this.delegate = delegate;
        this.capture = capture;
        this.poolName = poolName;
        this.id = id;
        this.acquiredRequestId = acquired.requestId();
        this.acquiredTransactionId = acquired.transactionId();
    }

    static Connection wrap(Connection delegate, CaptureSession capture, String poolName, long id,
                           CaptureSession.Observation acquired) {
        JdbcLease lease = new JdbcLease(delegate, capture, poolName, id, acquired);
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class}, lease::invokeConnection);
    }

    private Object invokeConnection(Object proxy, Method method, Object[] args) throws Throwable {
        String api = method.getName();
        String type = switch (api) {
            case "close" -> "LEASE_RELEASE";
            case "commit" -> "JDBC_COMMIT";
            case "rollback" -> "JDBC_ROLLBACK";
            case "createStatement", "prepareStatement", "prepareCall", "setAutoCommit", "setReadOnly",
                 "setTransactionIsolation", "setSavepoint", "releaseSavepoint" -> "JDBC_OTHER";
            default -> null;
        };
        Object result = type == null ? invokeWrapper(proxy, delegate, method, args)
                : observe(delegate, method, args, type, null);
        if (result instanceof Statement statement && ("createStatement".equals(api)
                || "prepareStatement".equals(api) || "prepareCall".equals(api))) {
            NormalizedSql preparedSql = extractNormalizedSql(args);
            return wrapStatement(statement, (Connection) proxy, preparedSql);
        }
        return result;
    }

    private Statement wrapStatement(Statement statement, Connection applicationConnection, NormalizedSql preparedSql) {
        Class<?> api = switch (statement) {
            case CallableStatement ignored -> CallableStatement.class;
            case PreparedStatement ignored -> PreparedStatement.class;
            default -> Statement.class;
        };
        return (Statement) Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, (proxy, method, args) -> {
            String name = method.getName();
            if (name.startsWith("execute")) {
                NormalizedSql sql = preparedSql != null ? preparedSql : extractNormalizedSql(args);
                return observe(statement, method, args, "JDBC_EXECUTE", sql);
            }
            Object result = invokeWrapper(proxy, statement, method, args);
            if ("getConnection".equals(name) && result == delegate) {
                return applicationConnection;
            }
            return result;
        });
    }

    private NormalizedSql extractNormalizedSql(Object[] args) {
        if (args == null || args.length == 0 || !(args[0] instanceof String rawSql)) {
            return null;
        }
        return SqlNormalizer.normalize(rawSql, capture.sqlFingerprintMode()).orElse(null);
    }

    private Object observe(Object target, Method method, Object[] args, String type, NormalizedSql sql)
            throws Throwable {
        boolean release = "LEASE_RELEASE".equals(type);
        CaptureSession.Observation call = capture.begin();
        Object result;
        try {
            result = invokeDelegate(target, method, args);
        } catch (Throwable original) {
            long end = capture.now();
            record(call, end, type, method, sql, original, 0);
            throw original;
        }
        long end = capture.now();
        if (release && !returned.compareAndSet(false, true)) {
            capture.cancel(call);
        } else {
            record(call, end, type, method, sql, null, release ? -1 : 0);
        }
        return result;
    }

    private void record(CaptureSession.Observation call, long end, String type, Method method,
                        NormalizedSql sql, Throwable failure, int leaseDelta) {
        if (call == null) {
            return;
        }
        long eventId = capture.nextEventId();
        long start = call.start();
        long duration = end - start;
        String outcome = failure == null ? "SUCCESS" : "FAILURE";
        var error = CaptureSession.safeError(failure);
        ScreeEvent event = switch (type) {
            case "JDBC_EXECUTE" -> new JdbcExecuteEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                    call.threadId(), call.requestId(), call.transactionId(), poolName, id, method.getName(),
                    acquiredRequestId, acquiredTransactionId,
                    sql == null ? null : sql.fingerprint(),
                    sql == null ? null : sql.template(),
                    sql == null ? null : sql.kind().name(),
                    outcome, error
            );
            case "JDBC_COMMIT" -> new JdbcCommitEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                    call.threadId(), call.requestId(), call.transactionId(), poolName, id, method.getName(),
                    acquiredRequestId, acquiredTransactionId, outcome, error
            );
            case "JDBC_ROLLBACK" -> new JdbcRollbackEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                    call.threadId(), call.requestId(), call.transactionId(), poolName, id, method.getName(),
                    method.getParameterCount() == 0 ? "TRANSACTION" : "SAVEPOINT",
                    acquiredRequestId, acquiredTransactionId, outcome, error
            );
            case "LEASE_RELEASE" -> new LeaseReleaseEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                    call.threadId(), call.requestId(), call.transactionId(), poolName, id, method.getName(),
                    acquiredRequestId, acquiredTransactionId, outcome, error
            );
            default -> new JdbcOtherEvent(
                    ScreeEvent.SCHEMA_VERSION, capture.captureId(), eventId, type, start, end, duration,
                    call.threadId(), call.requestId(), call.transactionId(), poolName, id, method.getName(),
                    acquiredRequestId, acquiredTransactionId, outcome, error
            );
        };
        capture.record(call, event, leaseDelta);
    }

    private static Object invokeWrapper(Object proxy, Object target, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if (method.getDeclaringClass() == Object.class) {
            return switch (name) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> "Scree JDBC wrapper";
            };
        }
        if (("unwrap".equals(name) || "isWrapperFor".equals(name))
                && args[0] instanceof Class<?> type && type.isInstance(proxy)) {
            return "unwrap".equals(name) ? proxy : true;
        }
        return invokeDelegate(target, method, args);
    }

    private static Object invokeDelegate(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException invocation) {
            throw invocation.getCause();
        }
    }
}
