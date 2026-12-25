package io.github.guseoh.scree.starter.jmh;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.guseoh.scree.capture.CaptureConfig;
import io.github.guseoh.scree.capture.CaptureSession;
import io.github.guseoh.scree.capture.InstrumentedDataSource;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Formal JMH microbenchmark measuring per-query JDBC lease overhead across:
 * 1) Raw HikariCP (Baseline)
 * 2) Scree InstrumentedDataSource in IDLE mode (single volatile null check)
 * 3) Scree CAPTURING with HASH_ONLY SQL fingerprinting
 * 4) Scree CAPTURING with NORMALIZED SQL fingerprinting
 *
 * Run via: {@code ./gradlew --no-daemon :starter:runJmh}
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class ScreeJmhBenchmark {
    private static final String QUERY = "SELECT id, label FROM jmh_items WHERE id = ?";

    private Path tempDir;
    private HikariDataSource rawHikari;
    private DataSource idleDs;
    private DataSource hashCapturingDs;
    private DataSource normCapturingDs;
    private CaptureSession hashSession;
    private CaptureSession normSession;
    private int counter;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        tempDir = Files.createTempDirectory("scree-jmh-");
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("jmh-pool");
        cfg.setJdbcUrl("jdbc:h2:mem:scree_jmh;DB_CLOSE_DELAY=-1");
        cfg.setUsername("sa");
        cfg.setPassword("");
        cfg.setMaximumPoolSize(4);
        rawHikari = new HikariDataSource(cfg);

        try (Connection c = rawHikari.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS jmh_items (id INT PRIMARY KEY, label VARCHAR(64))");
            s.execute("MERGE INTO jmh_items VALUES (1, 'alpha'), (2, 'beta'), (3, 'gamma'), (4, 'delta')");
        }

        AtomicReference<CaptureSession> nullSession = new AtomicReference<>(null);
        idleDs = new InstrumentedDataSource(rawHikari, "jmh-pool", nullSession::get);

        hashSession = CaptureSession.open(tempDir.resolve("hash.jsonl"), new CaptureConfig(
                "jmh-hash", List.of("jmh"), 16_384, Duration.ofSeconds(3),
                CaptureConfig.DEFAULT_FLUSH_INTERVAL, CaptureConfig.DEFAULT_FLUSH_BATCH_SIZE,
                SqlFingerprintMode.HASH_ONLY, "jmh-pool", 4, null));
        hashCapturingDs = new InstrumentedDataSource(rawHikari, "jmh-pool", hashSession);

        normSession = CaptureSession.open(tempDir.resolve("norm.jsonl"), new CaptureConfig(
                "jmh-norm", List.of("jmh"), 16_384, Duration.ofSeconds(3),
                CaptureConfig.DEFAULT_FLUSH_INTERVAL, CaptureConfig.DEFAULT_FLUSH_BATCH_SIZE,
                SqlFingerprintMode.NORMALIZED, "jmh-pool", 4, null));
        normCapturingDs = new InstrumentedDataSource(rawHikari, "jmh-pool", normSession);
    }

    @TearDown(Level.Trial)
    public void tearDown() throws Exception {
        if (hashSession != null) hashSession.close();
        if (normSession != null) normSession.close();
        if (rawHikari != null) rawHikari.close();
        if (tempDir != null) {
            try (var stream = Files.walk(tempDir)) {
                stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                });
            }
        }
    }

    @Benchmark
    public void baseline_rawHikari(Blackhole bh) throws Exception {
        runQuery(rawHikari, bh);
    }

    @Benchmark
    public void scree_idle(Blackhole bh) throws Exception {
        runQuery(idleDs, bh);
    }

    @Benchmark
    public void scree_capturing_hashOnly(Blackhole bh) throws Exception {
        runQuery(hashCapturingDs, bh);
    }

    @Benchmark
    public void scree_capturing_normalized(Blackhole bh) throws Exception {
        runQuery(normCapturingDs, bh);
    }

    private void runQuery(DataSource ds, Blackhole bh) throws Exception {
        int id = (++counter & 3) + 1;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(QUERY)) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    bh.consume(rs.getInt(1));
                    bh.consume(rs.getString(2));
                }
            }
        }
    }
}
