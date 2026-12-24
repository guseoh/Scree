package io.github.guseoh.scree.capture;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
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
        acquiredRequestId = acquired.requestId();
        acquiredTransactionId = acquired.transactionId();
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
                : observe(delegate, method, args, type);
        if (result instanceof Statement statement && ("createStatement".equals(api)
                || "prepareStatement".equals(api) || "prepareCall".equals(api))) {
            return wrapStatement(statement, (Connection) proxy);
        }
        return result;
    }

    private Statement wrapStatement(Statement statement, Connection applicationConnection) {
        Class<?> api = switch (statement) {
            case CallableStatement ignored -> CallableStatement.class;
            case PreparedStatement ignored -> PreparedStatement.class;
            default -> Statement.class;
        };
        return (Statement) Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, (proxy, method, args) -> {
            String name = method.getName();
            if (name.startsWith("execute")) {
                return observe(statement, method, args, "JDBC_EXECUTE");
            }
            Object result = invokeWrapper(proxy, statement, method, args);
            if ("getConnection".equals(name) && result == delegate) {
                return applicationConnection;
            }
            return result;
        });
    }

    private Object observe(Object target, Method method, Object[] args, String type) throws Throwable {
        boolean release = "LEASE_RELEASE".equals(type);
        CaptureSession.Observation call = capture.begin();
        Object result;
        try {
            result = invokeDelegate(target, method, args);
        } catch (Throwable original) {
            long end = capture.now();
            record(call, end, type, method, original, 0);
            throw original;
        }
        long end = capture.now();
        if (release && !returned.compareAndSet(false, true)) {
            capture.cancel(call);
        } else {
            record(call, end, type, method, null, release ? -1 : 0);
        }
        return result;
    }

    private void record(CaptureSession.Observation call, long end, String type, Method method,
                        Throwable failure, int leaseDelta) {
        if (call == null) {
            return;
        }
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("poolName", poolName);
        attributes.put("leaseId", id);
        attributes.put("jdbcMethod", method.getName());
        if ("JDBC_ROLLBACK".equals(type)) {
            attributes.put("rollbackScope", method.getParameterCount() == 0 ? "TRANSACTION" : "SAVEPOINT");
        }
        CaptureSession.putIfKnown(attributes, "acquiredRequestId", acquiredRequestId);
        CaptureSession.putIfKnown(attributes, "acquiredTransactionId", acquiredTransactionId);
        attributes.put("outcome", failure == null ? "SUCCESS" : "FAILURE");
        capture.record(call, end, type, attributes, failure, leaseDelta);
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
