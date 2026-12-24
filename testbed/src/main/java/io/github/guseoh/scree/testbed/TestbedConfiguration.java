package io.github.guseoh.scree.testbed;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.guseoh.scree.capture.CaptureRequestFilter;
import io.github.guseoh.scree.capture.CaptureSession;
import io.github.guseoh.scree.capture.CaptureTransactionListener;
import io.github.guseoh.scree.capture.InstrumentedDataSource;
import org.springframework.beans.factory.ObjectProvider;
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
import java.time.Duration;
import java.util.List;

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

    @Bean(destroyMethod = "")
    @Primary
    DataSource dataSource(HikariDataSource hikariPool, ObjectProvider<CaptureSession> capture) {
        CaptureSession session = capture.getIfAvailable();
        return session == null ? hikariPool : new InstrumentedDataSource(hikariPool, hikariPool.getPoolName(), session);
    }

    @Bean
    @ConditionalOnProperty("scree.capture.path")
    CaptureSession captureSession(Environment env) throws IOException {
        return CaptureSession.open(Path.of(env.getRequiredProperty("scree.capture.path")),
                env.getProperty("scree.capture.capacity", Integer.class, 4096), Duration.ofSeconds(5));
    }

    @Bean
    @ConditionalOnProperty("scree.capture.path")
    CaptureRequestFilter captureRequestFilter(CaptureSession capture) {
        return new CaptureRequestFilter(capture);
    }

    @Bean
    JdbcTransactionManager transactionManager(DataSource dataSource, ObjectProvider<CaptureSession> capture) {
        JdbcTransactionManager manager = new JdbcTransactionManager(dataSource);
        capture.ifAvailable(session -> manager.setTransactionExecutionListeners(
                List.of(new CaptureTransactionListener(session))));
        return manager;
    }

    @Bean
    TransactionTemplate transactionTemplate(JdbcTransactionManager manager) {
        return new TransactionTemplate(manager);
    }
}
