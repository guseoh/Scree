package io.github.guseoh.scree.testbed;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.github.guseoh.scree.capture.CaptureConfig;
import io.github.guseoh.scree.capture.CaptureControlFilter;
import io.github.guseoh.scree.capture.CaptureController;
import io.github.guseoh.scree.capture.CaptureRequestFilter;
import io.github.guseoh.scree.capture.CaptureSession;
import io.github.guseoh.scree.capture.CaptureTransactionListener;
import io.github.guseoh.scree.capture.InstrumentedDataSource;
import io.github.guseoh.scree.capture.MySqlLockPoller;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

@Configuration(proxyBeanMethods = false)
class TestbedConfiguration {
    @Bean
    HikariDataSource hikariPool(Environment env) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("scree-testbed");
        config.setJdbcUrl(env.getRequiredProperty("spring.datasource.url"));
        config.setUsername(env.getRequiredProperty("spring.datasource.username"));
        config.setPassword(env.getRequiredProperty("spring.datasource.password"));
        config.setMaximumPoolSize(env.getProperty("scree.testbed.pool-size", Integer.class, 1));
        config.setConnectionTimeout(env.getProperty("scree.testbed.acquire-timeout-ms", Long.class, 500L));
        return new HikariDataSource(config);
    }

    @Bean
    @ConditionalOnProperty("scree.control.enabled")
    CaptureController captureController(Environment env, HikariDataSource hikariPool) {
        Path capturesDir = Path.of(env.getRequiredProperty("scree.captures.dir"));
        String jdbcUrl = env.getRequiredProperty("spring.datasource.url");
        String user = env.getRequiredProperty("spring.datasource.username");
        String pass = env.getRequiredProperty("spring.datasource.password");
        MySqlLockPoller.MonitorConnectionFactory monitorFactory =
                () -> DriverManager.getConnection(jdbcUrl, user, pass);
        return new CaptureController(
                capturesDir,
                env.getProperty("spring.application.name", "scree-testbed"),
                hikariPool.getPoolName(),
                hikariPool.getMaximumPoolSize(),
                () -> {
                    HikariPoolMXBean mx = hikariPool.getHikariPoolMXBean();
                    return mx == null ? CaptureController.PoolMetrics.UNKNOWN
                            : new CaptureController.PoolMetrics(mx.getActiveConnections(), mx.getThreadsAwaitingConnection());
                },
                CaptureConfig.DEFAULT_DRAIN_TIMEOUT,
                monitorFactory
        );
    }

    @Bean
    @ConditionalOnProperty("scree.capture.path")
    @ConditionalOnMissingBean(CaptureController.class)
    CaptureSession captureSession(Environment env, HikariDataSource hikariPool) throws IOException {
        return CaptureSession.open(Path.of(env.getRequiredProperty("scree.capture.path")),
                new CaptureConfig(
                        "testbed-static", List.of(),
                        env.getProperty("scree.capture.capacity", Integer.class, 4096),
                        Duration.ofSeconds(5),
                        CaptureConfig.DEFAULT_FLUSH_INTERVAL,
                        CaptureConfig.DEFAULT_FLUSH_BATCH_SIZE,
                        SqlFingerprintMode.NORMALIZED,
                        hikariPool.getPoolName(),
                        hikariPool.getMaximumPoolSize(),
                        null
                ));
    }

    @Bean
    @ConditionalOnProperty("scree.control.enabled")
    CaptureControlFilter captureControlFilter(CaptureController controller, Environment env) {
        boolean prodActive = Arrays.stream(env.getActiveProfiles())
                .anyMatch(p -> "prod".equalsIgnoreCase(p) || "production".equalsIgnoreCase(p));
        return new CaptureControlFilter(
                controller,
                env.getProperty("scree.control.base-path", CaptureControlFilter.DEFAULT_BASE_PATH),
                env.getProperty("scree.control.enabled", Boolean.class, false),
                prodActive,
                env.getProperty("scree.control.allow-in-prod", Boolean.class, false)
        );
    }

    @Bean(destroyMethod = "")
    @Primary
    DataSource dataSource(HikariDataSource hikariPool,
                          ObjectProvider<CaptureSession> capture,
                          ObjectProvider<CaptureController> controller) {
        Supplier<CaptureSession> supplier = sessionSupplier(capture, controller);
        return supplier == null ? hikariPool : new InstrumentedDataSource(hikariPool, hikariPool.getPoolName(), supplier);
    }

    @Bean
    CaptureRequestFilter captureRequestFilter(Environment env,
                                              ObjectProvider<CaptureSession> capture,
                                              ObjectProvider<CaptureController> controller) {
        Supplier<CaptureSession> supplier = sessionSupplier(capture, controller);
        String controlBasePath = env.getProperty("scree.control.base-path", CaptureControlFilter.DEFAULT_BASE_PATH);
        return new CaptureRequestFilter(supplier == null ? () -> null : supplier, controlBasePath);
    }

    @Bean
    JdbcTransactionManager transactionManager(DataSource dataSource,
                                              ObjectProvider<CaptureSession> capture,
                                              ObjectProvider<CaptureController> controller) {
        JdbcTransactionManager manager = new JdbcTransactionManager(dataSource);
        Supplier<CaptureSession> supplier = sessionSupplier(capture, controller);
        if (supplier != null) {
            manager.setTransactionExecutionListeners(List.of(new CaptureTransactionListener(supplier, "JDBC")));
        }
        return manager;
    }

    @Bean
    TransactionTemplate transactionTemplate(JdbcTransactionManager manager) {
        return new TransactionTemplate(manager);
    }

    private static Supplier<CaptureSession> sessionSupplier(ObjectProvider<CaptureSession> capture,
                                                            ObjectProvider<CaptureController> controller) {
        CaptureController dynamic = controller.getIfAvailable();
        if (dynamic != null) {
            return dynamic::current;
        }
        CaptureSession staticSession = capture.getIfAvailable();
        return staticSession == null ? null : () -> staticSession;
    }
}
