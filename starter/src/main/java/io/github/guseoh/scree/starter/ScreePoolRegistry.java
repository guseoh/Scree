package io.github.guseoh.scree.starter;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.github.guseoh.scree.capture.CaptureController.PoolInfo;
import io.github.guseoh.scree.capture.CaptureController.PoolMetrics;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.util.ClassUtils;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Thread-safe multi-pool registry holding discovered HikariCP metadata (e.g. Primary + Read Replica)
 * without requiring HikariCP at runtime.
 */
public final class ScreePoolRegistry {
    private static final boolean HIKARI_PRESENT =
            ClassUtils.isPresent("com.zaxxer.hikari.HikariDataSource", ScreePoolRegistry.class.getClassLoader());

    private final Map<String, RegisteredPool> pools = Collections.synchronizedMap(new LinkedHashMap<>());

    /**
     * Inspects the given DataSource (unwrapping DelegatingDataSource chains), registers any
     * discovered HikariDataSource, and returns its specific pool name (or null if not HikariCP).
     */
    public String inspectAndRegister(DataSource dataSource) {
        if (!HIKARI_PRESENT || dataSource == null) {
            return null;
        }
        DataSource cursor = dataSource;
        Set<DataSource> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while (cursor != null && visited.add(cursor)) {
            RegisteredPool found = HikariSupport.tryInspect(cursor);
            if (found != null) {
                String key = (found.poolName() != null && !found.poolName().isBlank())
                        ? found.poolName() : "hikari-" + System.identityHashCode(cursor);
                pools.putIfAbsent(key, found);
                return found.poolName();
            }
            if (cursor instanceof DelegatingDataSource delegating) {
                cursor = delegating.getTargetDataSource();
            } else {
                return null;
            }
        }
        return null;
    }

    public String poolName() {
        List<RegisteredPool> snapshot = snapshotPools();
        if (snapshot.isEmpty()) {
            return null;
        }
        if (snapshot.size() == 1) {
            return snapshot.getFirst().poolName();
        }
        return snapshot.getFirst().poolName() + " (+" + (snapshot.size() - 1) + ")";
    }

    public List<String> poolNames() {
        List<RegisteredPool> snapshot = snapshotPools();
        List<String> names = new ArrayList<>(snapshot.size());
        for (RegisteredPool p : snapshot) {
            if (p.poolName() != null && !p.poolName().isBlank()) {
                names.add(p.poolName());
            }
        }
        return List.copyOf(names);
    }

    public PoolInfo poolInfo() {
        List<RegisteredPool> snapshot = snapshotPools();
        if (snapshot.isEmpty()) {
            return PoolInfo.UNKNOWN;
        }
        if (snapshot.size() == 1) {
            RegisteredPool only = snapshot.getFirst();
            return new PoolInfo(only.poolName(), only.maxPoolSize());
        }
        Map<String, Integer> limits = new LinkedHashMap<>();
        int totalMax = 0;
        boolean anyMax = false;
        for (RegisteredPool p : snapshot) {
            if (p.maxPoolSize() != null) {
                if (p.poolName() != null) limits.put(p.poolName(), p.maxPoolSize());
                totalMax += p.maxPoolSize();
                anyMax = true;
            }
        }
        return new PoolInfo(poolName(), anyMax ? totalMax : null, Map.copyOf(limits));
    }

    public PoolMetrics poolMetrics() {
        List<RegisteredPool> snapshot = snapshotPools();
        if (snapshot.isEmpty()) {
            return PoolMetrics.UNKNOWN;
        }
        int totalActive = 0;
        int totalPending = 0;
        boolean anyMetric = false;
        for (RegisteredPool p : snapshot) {
            PoolMetrics m = p.metricsReader().read();
            if (m.activeConnections() != null) {
                totalActive += m.activeConnections();
                anyMetric = true;
            }
            if (m.pendingThreads() != null) {
                totalPending += m.pendingThreads();
                anyMetric = true;
            }
        }
        return anyMetric ? new PoolMetrics(totalActive, totalPending) : PoolMetrics.UNKNOWN;
    }

    public JdbcCredentials jdbcCredentials() {
        for (RegisteredPool p : snapshotPools()) {
            if (p.credentials() != null && p.credentials().url() != null && !p.credentials().url().isBlank()) {
                return p.credentials();
            }
        }
        return null;
    }

    private List<RegisteredPool> snapshotPools() {
        synchronized (pools) {
            return List.copyOf(pools.values());
        }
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
