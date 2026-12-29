package io.github.guseoh.scree.starter;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.guseoh.scree.capture.CaptureSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MultiDataSourceStarterTest {

    @Test
    void registersAndTagsPrimaryAndReplicaPoolsIndependently(@TempDir Path tempDir) throws Exception {
        HikariDataSource primary = createH2Hikari("pool-primary", 4);
        HikariDataSource replica = createH2Hikari("pool-replica", 6);
        try {
            ScreePoolRegistry registry = new ScreePoolRegistry();
            ScreeSessionHolder holder = new ScreeSessionHolder();
            ScreeDataSourceBeanPostProcessor bpp = new ScreeDataSourceBeanPostProcessor(holder, registry);

            DataSource wrappedPrimary = (DataSource) bpp.postProcessAfterInitialization(primary, "primaryDataSource");
            DataSource wrappedReplica = (DataSource) bpp.postProcessAfterInitialization(replica, "replicaDataSource");

            assertEquals(List.of("pool-primary", "pool-replica"), registry.poolNames());
            assertEquals(10, registry.poolInfo().maxPoolSize());
            assertEquals(2, registry.poolInfo().limits().size());
            assertTrue(registry.poolName().contains("pool-primary"));
            assertTrue(registry.poolName().contains("+1"));

            Path eventsPath = tempDir.resolve("multi-pool.jsonl");
            try (CaptureSession session = CaptureSession.open(eventsPath, 256, Duration.ofSeconds(2))) {
                holder.bind(() -> session);
                try (Connection c1 = wrappedPrimary.getConnection(); Statement s1 = c1.createStatement()) {
                    s1.execute("SELECT 1");
                }
                try (Connection c2 = wrappedReplica.getConnection(); Statement s2 = c2.createStatement()) {
                    s2.execute("SELECT 2");
                }
            }

            String jsonl = Files.readString(eventsPath);
            assertTrue(jsonl.contains("\"poolName\":\"pool-primary\""));
            assertTrue(jsonl.contains("\"poolName\":\"pool-replica\""));
        } finally {
            primary.close();
            replica.close();
        }
    }

    private static HikariDataSource createH2Hikari(String poolName, int maxPoolSize) {
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName(poolName);
        cfg.setJdbcUrl("jdbc:h2:mem:" + poolName.replace('-', '_') + ";DB_CLOSE_DELAY=-1");
        cfg.setUsername("sa");
        cfg.setPassword("");
        cfg.setMaximumPoolSize(maxPoolSize);
        return new HikariDataSource(cfg);
    }
}
