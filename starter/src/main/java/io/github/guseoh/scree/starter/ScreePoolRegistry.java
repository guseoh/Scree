package io.github.guseoh.scree.starter;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.github.guseoh.scree.capture.CaptureController.PoolInfo;
import io.github.guseoh.scree.capture.CaptureController.PoolMetrics;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.util.ClassUtils;

import javax.sql.DataSource;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe registry holding discovered HikariCP metadata without requiring HikariCP at runtime.
 */
public final class ScreePoolRegistry {
    private static final boolean HIKARI_PRESENT =
            ClassUtils.isPresent("com.zaxxer.hikari.HikariDataSource", ScreePoolRegistry.class.getClassLoader());

    private final AtomicReference<RegisteredPool> registered = new AtomicReference<>();

    public void inspectAndRegister(DataSource dataSource) {
        if (!HIKARI_PRESENT || dataSource == null) {
            return;
        }
        DataSource cursor = dataSource;
        Set<DataSource> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while (cursor != null && visited.add(cursor)) {
            RegisteredPool found = HikariSupport.tryInspect(cursor);
            if (found != null) {
                registered.compareAndSet(null, found);
                return;
            }
            if (cursor instanceof DelegatingDataSource delegating) {
                cursor = delegating.getTargetDataSource();
            } else {
                return;
            }
        }
    }

    public String poolName() {
        RegisteredPool pool = registered.get();
        return pool == null ? null : pool.poolName();
    }

    public PoolInfo poolInfo() {
        RegisteredPool pool = registered.get();
        if (pool == null) {
            return PoolInfo.UNKNOWN;
        }
        return new PoolInfo(pool.poolName(), pool.maxPoolSize());
    }

    public PoolMetrics poolMetrics() {
        RegisteredPool pool = registered.get();
        if (pool == null) {
            return PoolMetrics.UNKNOWN;
        }
        return pool.metricsReader().read();
    }

    public JdbcCredentials jdbcCredentials() {
        RegisteredPool pool = registered.get();
        return pool == null ? null : pool.credentials();
    }

    public record JdbcCredentials(String url, String username, String password) {}

    @FunctionalInterface
    interface MetricsReader {
        PoolMetrics read();
    }

    record RegisteredPool(String poolName, Integer maxPoolSize, JdbcCredentials credentials, MetricsReader metricsReader) {}

    /** Isolated nested class so HikariCP classes are only linked when present on the classpath. */
    private static final class HikariSupport {
        private HikariSupport() {}

        static RegisteredPool tryInspect(DataSource candidate) {
            if (!(candidate instanceof HikariDataSource hikari)) {
                return null;
            }
            JdbcCredentials creds = new JdbcCredentials(
                    hikari.getJdbcUrl(), hikari.getUsername(), hikari.getPassword());
            return new RegisteredPool(
                    hikari.getPoolName(),
                    hikari.getMaximumPoolSize(),
                    creds,
                    () -> {
                        HikariPoolMXBean mx = hikari.getHikariPoolMXBean();
                        if (mx == null) {
                            return PoolMetrics.UNKNOWN;
                        }
                        return new PoolMetrics(mx.getActiveConnections(), mx.getThreadsAwaitingConnection());
                    }
            );
        }
    }
}
