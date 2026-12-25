package io.github.guseoh.scree.starter;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.guseoh.scree.capture.CaptureControlFilter;
import io.github.guseoh.scree.capture.CaptureController;
import io.github.guseoh.scree.capture.CaptureRequestFilter;
import io.github.guseoh.scree.capture.CaptureSession;
import io.github.guseoh.scree.capture.CaptureTransactionListener;
import io.github.guseoh.scree.capture.InstrumentedDataSource;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ScreeAutoConfigurationTest {
    @TempDir Path temp;

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ScreeAutoConfiguration.class));

    @Test
    void wrapsDataSourceAndAttachesJdbcListenerByDefaultWithoutControlEndpoint() {
        runner.withUserConfiguration(HikariConfigBean.class, JdbcTxConfig.class)
                .run(ctx -> {
                    DataSource ds = ctx.getBean(DataSource.class);
                    assertInstanceOf(InstrumentedDataSource.class, ds);

                    JdbcTransactionManager txManager = ctx.getBean(JdbcTransactionManager.class);
                    assertTrue(txManager.getTransactionExecutionListeners().stream()
                            .anyMatch(CaptureTransactionListener.class::isInstance));
                    assertEquals("JDBC", ScreeTransactionManagerBeanPostProcessor.detectManagerType(txManager.getClass()));

                    assertFalse(ctx.containsBean("screeCaptureController"));
                    assertFalse(ctx.containsBean("screeCaptureControlFilterRegistration"));
                    assertTrue(ctx.containsBean("screeCaptureRequestFilterRegistration"));
                    assertInstanceOf(CaptureRequestFilter.class,
                            ctx.getBean("screeCaptureRequestFilterRegistration", FilterRegistrationBean.class).getFilter());
                });
    }

    @Test
    void disablesAllScreeBeansWhenScreeEnabledIsFalse() {
        runner.withPropertyValues("scree.enabled=false")
                .withUserConfiguration(HikariConfigBean.class, JdbcTxConfig.class)
                .run(ctx -> {
                    assertInstanceOf(HikariDataSource.class, ctx.getBean(DataSource.class));
                    assertFalse(ctx.containsBean("screeSessionHolder"));
                    assertFalse(ctx.containsBean("screeCaptureRequestFilterRegistration"));
                    JdbcTransactionManager txManager = ctx.getBean(JdbcTransactionManager.class);
                    assertTrue(txManager.getTransactionExecutionListeners().isEmpty());
                });
    }

    @Test
    void registersControllerAndControlFilterAndBlocksProdProfile() {
        runner.withPropertyValues(
                        "scree.control.enabled=true",
                        "scree.captures.dir=" + temp.resolve("caps"),
                        "spring.application.name=starter-test-app",
                        "spring.profiles.active=prod")
                .withUserConfiguration(HikariConfigBean.class, JdbcTxConfig.class)
                .run(ctx -> {
                    CaptureController controller = ctx.getBean(CaptureController.class);
                    CaptureController.StatusSnapshot status = controller.status();
                    assertEquals("IDLE", status.state());
                    assertEquals("starter-test-app", status.appName());
                    assertEquals("starter-hikari-test", status.poolName());
                    assertEquals(3, status.maxPoolSize());

                    @SuppressWarnings("unchecked")
                    FilterRegistrationBean<CaptureControlFilter> reg =
                            ctx.getBean("screeCaptureControlFilterRegistration", FilterRegistrationBean.class);
                    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/scree/status");
                    req.setRemoteAddr("127.0.0.1");
                    MockHttpServletResponse resp = new MockHttpServletResponse();
                    reg.getFilter().doFilter(req, resp, new MockFilterChain());
                    assertEquals(403, resp.getStatus());
                    assertTrue(resp.getContentAsString().contains("CONTROL_DISABLED_IN_PROD"));
                });
    }

    @Test
    void wrapsTargetBelowLazyConnectionDataSourceProxyAndPreservesLazyAcquisition() throws Exception {
        Path eventsPath = temp.resolve("lazy.jsonl");
        runner.withPropertyValues(
                        "scree.capture.path=" + eventsPath,
                        "scree.capture.label=lazy-test")
                .withUserConfiguration(InlineLazyDataSourceConfig.class)
                .run(ctx -> {
                    DataSource ds = ctx.getBean(DataSource.class);
                    LazyConnectionDataSourceProxy lazy = assertInstanceOf(LazyConnectionDataSourceProxy.class, ds);
                    assertInstanceOf(InstrumentedDataSource.class, lazy.getTargetDataSource());

                    TransactionTemplate txTemplate = ctx.getBean(TransactionTemplate.class);
                    // Empty transaction must acquire 0 physical connections / leases
                    txTemplate.executeWithoutResult(status -> {});

                    // SQL transaction using Spring's tx-bound connection must acquire exactly 1 lease lazily
                    txTemplate.executeWithoutResult(status -> {
                        Connection conn = DataSourceUtils.getConnection(lazy);
                        try (Statement st = conn.createStatement()) {
                            st.execute("SELECT 1");
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        } finally {
                            DataSourceUtils.releaseConnection(conn, lazy);
                        }
                    });
                    ctx.getBean(CaptureSession.class).close();
                });

        List<String> lines = Files.readAllLines(eventsPath);
        long acquires = lines.stream().filter(l -> l.contains("\"type\":\"LEASE_ACQUIRE\"")).count();
        long releases = lines.stream().filter(l -> l.contains("\"type\":\"LEASE_RELEASE\"")).count();
        assertEquals(1L, acquires, "Empty transaction must not trigger connection acquisition");
        assertEquals(1L, releases);

        int acquireIdx = -1;
        int sqlAfterBeginIdx = -1;
        int afterBeginCount = 0;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.contains("\"phase\":\"AFTER_BEGIN\"")) {
                afterBeginCount++;
                if (afterBeginCount == 2) {
                    sqlAfterBeginIdx = i;
                }
            } else if (line.contains("\"type\":\"LEASE_ACQUIRE\"")) {
                acquireIdx = i;
            }
        }
        assertEquals(2, afterBeginCount, "Both empty and SQL transactions should emit AFTER_BEGIN");
        assertTrue(sqlAfterBeginIdx >= 0 && acquireIdx > sqlAfterBeginIdx,
                "InstrumentedDataSource must sit below LazyConnectionDataSourceProxy so LEASE_ACQUIRE occurs after AFTER_BEGIN");
    }

    @Test
    void attachesJpaListenerWhilePreservingExistingCustomListener() {
        runner.withUserConfiguration(HikariConfigBean.class, JpaTxWithCustomListenerConfig.class)
                .run(ctx -> {
                    JpaTransactionManager txManager = ctx.getBean(JpaTransactionManager.class);
                    assertEquals("JPA", ScreeTransactionManagerBeanPostProcessor.detectManagerType(txManager.getClass()));
                    assertEquals(2, txManager.getTransactionExecutionListeners().size());
                    assertTrue(txManager.getTransactionExecutionListeners().stream()
                            .anyMatch(CaptureTransactionListener.class::isInstance));
                    assertTrue(txManager.getTransactionExecutionListeners().stream()
                            .anyMatch(CustomListener.class::isInstance));
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class HikariConfigBean {
        @Bean
        HikariDataSource hikariDataSource() {
            HikariConfig cfg = new HikariConfig();
            cfg.setPoolName("starter-hikari-test");
            cfg.setJdbcUrl("jdbc:h2:mem:startertest_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
            cfg.setUsername("sa");
            cfg.setPassword("");
            cfg.setMaximumPoolSize(3);
            return new HikariDataSource(cfg);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class JdbcTxConfig {
        @Bean
        JdbcTransactionManager jdbcTransactionManager(DataSource dataSource) {
            return new JdbcTransactionManager(dataSource);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class InlineLazyDataSourceConfig {
        @Bean
        DataSource dataSource() {
            HikariConfig cfg = new HikariConfig();
            cfg.setPoolName("inline-lazy-hikari");
            cfg.setJdbcUrl("jdbc:h2:mem:inlinelazy_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
            cfg.setUsername("sa");
            cfg.setPassword("");
            cfg.setMaximumPoolSize(2);
            LazyConnectionDataSourceProxy proxy = new LazyConnectionDataSourceProxy(new HikariDataSource(cfg));
            proxy.setDefaultAutoCommit(true);
            proxy.setDefaultTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            return proxy;
        }

        @Bean
        JdbcTransactionManager jdbcTransactionManager(DataSource dataSource) {
            return new JdbcTransactionManager(dataSource);
        }

        @Bean
        TransactionTemplate transactionTemplate(JdbcTransactionManager txManager) {
            return new TransactionTemplate(txManager);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class JpaTxWithCustomListenerConfig {
        @Bean
        JpaTransactionManager jpaTransactionManager() {
            EntityManagerFactory emf = (EntityManagerFactory) Proxy.newProxyInstance(
                    EntityManagerFactory.class.getClassLoader(),
                    new Class<?>[]{EntityManagerFactory.class},
                    (proxy, method, args) -> {
                        if ("toString".equals(method.getName())) return "MockEMF";
                        if ("hashCode".equals(method.getName())) return 42;
                        if ("equals".equals(method.getName())) return proxy == args[0];
                        return null;
                    });
            JpaTransactionManager mgr = new JpaTransactionManager(emf);
            mgr.addListener(new CustomListener());
            return mgr;
        }
    }

    static class CustomListener implements TransactionExecutionListener {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public void beforeBegin(TransactionExecution transaction) {
            calls.incrementAndGet();
        }
    }
}
