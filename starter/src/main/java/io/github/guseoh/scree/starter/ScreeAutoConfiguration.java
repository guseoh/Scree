package io.github.guseoh.scree.starter;

import io.github.guseoh.scree.capture.CaptureConfig;
import io.github.guseoh.scree.capture.CaptureControlFilter;
import io.github.guseoh.scree.capture.CaptureController;
import io.github.guseoh.scree.capture.CaptureHttpClientInterceptor;
import io.github.guseoh.scree.capture.CaptureRequestFilter;
import io.github.guseoh.scree.capture.CaptureSession;
import io.github.guseoh.scree.capture.LockPoller;
import io.github.guseoh.scree.capture.MySqlLockPoller;
import io.github.guseoh.scree.capture.PostgresLockPoller;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import jakarta.servlet.Filter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.List;

/**
 * Spring Boot auto-configuration for Scree JDBC/JPA/OSIV observation.
 *
 * <p>Attaches transparently via BeanPostProcessors so application domain code,
 * HikariDataSource, LazyConnectionDataSourceProxy, and JpaTransactionManager
 * require zero manual wiring.
 */
@AutoConfiguration
@ConditionalOnClass({DataSource.class, CaptureController.class})
@ConditionalOnProperty(prefix = "scree", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ScreeProperties.class)
public class ScreeAutoConfiguration {
    private static final Logger log = LoggerFactory.getLogger(ScreeAutoConfiguration.class);

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnMissingBean
    public static ScreePoolRegistry screePoolRegistry() {
        return new ScreePoolRegistry();
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnMissingBean
    public static ScreeSessionHolder screeSessionHolder() {
        return new ScreeSessionHolder();
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    public static ScreeDataSourceBeanPostProcessor screeDataSourceBeanPostProcessor(
            ScreeSessionHolder sessionHolder,
            ScreePoolRegistry poolRegistry) {
        return new ScreeDataSourceBeanPostProcessor(sessionHolder, poolRegistry);
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    public static ScreeTransactionManagerBeanPostProcessor screeTransactionManagerBeanPostProcessor(
            ScreeSessionHolder sessionHolder) {
        return new ScreeTransactionManagerBeanPostProcessor(sessionHolder);
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    public static BeanPostProcessor screeSessionBindingPostProcessor(ScreeSessionHolder sessionHolder) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                if (bean instanceof CaptureController controller) {
                    sessionHolder.bind(controller::current);
                } else if (bean instanceof CaptureSession session) {
                    sessionHolder.bindIfAbsent(() -> session);
                }
                return bean;
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean
    public CaptureHttpClientInterceptor screeHttpClientInterceptor(ScreeSessionHolder sessionHolder) {
        return new CaptureHttpClientInterceptor(sessionHolder);
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    public static BeanPostProcessor screeHttpClientBeanPostProcessor(ScreeSessionHolder sessionHolder) {
        CaptureHttpClientInterceptor interceptor = new CaptureHttpClientInterceptor(sessionHolder);
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                try {
                    if (bean instanceof RestTemplate restTemplate) {
                        List<ClientHttpRequestInterceptor> list = restTemplate.getInterceptors();
                        if (list.stream().noneMatch(CaptureHttpClientInterceptor.class::isInstance)) {
                            list.add(interceptor);
                        }
                    } else if (bean instanceof RestClient.Builder builder) {
                        builder.requestInterceptor(interceptor);
                    }
                } catch (RuntimeException | LinkageError failure) {
                    log.warn("Scree cannot observe HTTP client bean '{}' ({}). The application continues without it.",
                            beanName, failure.getClass().getName());
                }
                return bean;
            }
        };
    }

    @Bean
    @ConditionalOnProperty(prefix = "scree.control", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean
    public CaptureController screeCaptureController(
            ScreeProperties properties,
            Environment env,
            ScreePoolRegistry poolRegistry) {
        String appName = env.getProperty("spring.application.name", "spring-boot-app");
        return CaptureController.withPollerFactory(
                properties.getCaptures().getDir(),
                appName,
                poolRegistry::poolInfo,
                poolRegistry::poolMetrics,
                properties.getDrainTimeout(),
                () -> resolveLockPollerFactory(properties.getLockPolling(), env, poolRegistry)
        );
    }

    @Bean
    @ConditionalOnProperty(prefix = "scree.capture", name = "path")
    @ConditionalOnMissingBean({CaptureController.class, CaptureSession.class})
    public CaptureSession screeStaticCaptureSession(
            ScreeProperties properties,
            ObjectProvider<DataSource> dataSourceProvider,
            ScreePoolRegistry poolRegistry,
            ScreeSessionHolder sessionHolder) throws IOException {
        // Ensure DataSource BPP ran so pool metadata is captured before opening the static session.
        dataSourceProvider.getIfAvailable();
        CaptureController.PoolInfo poolInfo = poolRegistry.poolInfo();
        ScreeProperties.StaticCapture staticCfg = properties.getCapture();
        CaptureSession session = CaptureSession.open(
                staticCfg.getPath(),
                new CaptureConfig(
                        staticCfg.getLabel(),
                        List.of(),
                        staticCfg.getCapacity(),
                        properties.getDrainTimeout(),
                        CaptureConfig.DEFAULT_FLUSH_INTERVAL,
                        CaptureConfig.DEFAULT_FLUSH_BATCH_SIZE,
                        SqlFingerprintMode.NORMALIZED,
                        poolInfo.poolName(),
                        poolInfo.maxPoolSize(),
                        null
                )
        );
        sessionHolder.bindIfAbsent(() -> session);
        return session;
    }

    private static LockPoller.Factory resolveLockPollerFactory(
            ScreeProperties.LockPolling cfg,
            Environment env,
            ScreePoolRegistry poolRegistry) {
        if (!cfg.isEnabled()) {
            return null;
        }
        ScreePoolRegistry.JdbcCredentials creds = poolRegistry.jdbcCredentials();
        String url = firstNonBlank(cfg.getUrl(), creds == null ? null : creds.url(),
                env.getProperty("spring.datasource.url"));
        if (url == null) {
            return null;
        }
        boolean isMysql = url.startsWith("jdbc:mysql:");
        boolean isPostgres = url.startsWith("jdbc:postgresql:");
        if (!isMysql && !isPostgres) {
            return null;
        }
        String user = firstNonBlank(cfg.getUsername(), creds == null ? null : creds.username(),
                env.getProperty("spring.datasource.username"));
        String pass = cfg.getPassword() != null ? cfg.getPassword()
                : (creds != null && creds.password() != null ? creds.password()
                : env.getProperty("spring.datasource.password"));
        MySqlLockPoller.MonitorConnectionFactory factory = () -> DriverManager.getConnection(url, user, pass);
        return isPostgres
                ? (session, interval) -> new PostgresLockPoller(session, factory, interval)
                : (session, interval) -> new MySqlLockPoller(session, factory, interval);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass({Filter.class, FilterRegistrationBean.class, OncePerRequestFilter.class})
    static class ServletFilterConfiguration {

        @Bean
        @ConditionalOnProperty(prefix = "scree.control", name = "enabled", havingValue = "true")
        @ConditionalOnMissingBean({CaptureControlFilter.class})
        FilterRegistrationBean<CaptureControlFilter> screeCaptureControlFilterRegistration(
                CaptureController controller,
                ScreeProperties properties,
                Environment env) {
            boolean prodActive = Arrays.stream(env.getActiveProfiles())
                    .anyMatch(p -> "prod".equalsIgnoreCase(p) || "production".equalsIgnoreCase(p));
            boolean allowInProd = properties.getControl().isAllowInProd();
            if (prodActive && !allowInProd) {
                log.warn("Scree control endpoint is blocked because a production profile is active "
                        + "(set scree.control.allow-in-prod=true to override).");
            }
            CaptureControlFilter filter = new CaptureControlFilter(
                    controller,
                    properties.getControl().getBasePath(),
                    properties.getControl().isEnabled(),
                    prodActive,
                    allowInProd
            );
            FilterRegistrationBean<CaptureControlFilter> reg = new FilterRegistrationBean<>(filter);
            reg.setName("screeCaptureControlFilter");
            reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
            reg.addUrlPatterns("/*");
            return reg;
        }

        @Bean
        @ConditionalOnMissingBean({CaptureRequestFilter.class})
        FilterRegistrationBean<CaptureRequestFilter> screeCaptureRequestFilterRegistration(
                ScreeSessionHolder sessionHolder,
                ScreeProperties properties) {
            CaptureRequestFilter filter = new CaptureRequestFilter(
                    sessionHolder,
                    properties.getControl().getBasePath()
            );
            FilterRegistrationBean<CaptureRequestFilter> reg = new FilterRegistrationBean<>(filter);
            reg.setName("screeCaptureRequestFilter");
            reg.setDispatcherTypes(jakarta.servlet.DispatcherType.REQUEST, jakarta.servlet.DispatcherType.ERROR);
            reg.setAsyncSupported(true);
            reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
            reg.addUrlPatterns("/*");
            return reg;
        }
    }
}
