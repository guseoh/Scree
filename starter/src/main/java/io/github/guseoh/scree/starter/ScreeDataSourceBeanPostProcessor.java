package io.github.guseoh.scree.starter;

import io.github.guseoh.scree.capture.InstrumentedDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;

import javax.sql.DataSource;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;

/**
 * Automatically wraps DataSource beans with InstrumentedDataSource while staying strictly
 * below any LazyConnectionDataSourceProxy so lazy connection acquisition boundaries are preserved.
 */
public final class ScreeDataSourceBeanPostProcessor implements BeanPostProcessor, Ordered {
    public static final int ORDER = Ordered.LOWEST_PRECEDENCE - 10;
    private static final Logger log = LoggerFactory.getLogger(ScreeDataSourceBeanPostProcessor.class);

    private final ScreeSessionHolder sessionHolder;
    private final ScreePoolRegistry poolRegistry;

    public ScreeDataSourceBeanPostProcessor(ScreeSessionHolder sessionHolder, ScreePoolRegistry poolRegistry) {
        this.sessionHolder = Objects.requireNonNull(sessionHolder, "sessionHolder");
        this.poolRegistry = Objects.requireNonNull(poolRegistry, "poolRegistry");
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (!(bean instanceof DataSource dataSource)) {
            return bean;
        }
        try {
            String discoveredPool = poolRegistry.inspectAndRegister(dataSource);
            return wrapIfNeeded(dataSource, beanName, discoveredPool);
        } catch (RuntimeException | LinkageError failure) {
            // The message may contain a JDBC URL, so only the type is logged.
            log.warn("Scree cannot observe DataSource bean '{}' ({}). The application continues without it.",
                    beanName, failure.getClass().getName());
            return bean;
        }
    }

    private DataSource wrapIfNeeded(DataSource dataSource, String beanName, String discoveredPool) {
        if (alreadyInstrumented(dataSource)) {
            return dataSource;
        }
        if (dataSource instanceof LazyConnectionDataSourceProxy lazy) {
            DataSource target = lazy.getTargetDataSource();
            if (target != null && !alreadyInstrumented(target)) {
                String innerPool = poolRegistry.inspectAndRegister(target);
                lazy.setTargetDataSource(wrapIfNeeded(target, beanName, innerPool != null ? innerPool : discoveredPool));
            }
            return lazy;
        }
        String poolName = resolvePoolName(dataSource, beanName, discoveredPool);
        return new InstrumentedDataSource(dataSource, poolName, sessionHolder);
    }

    private String resolvePoolName(DataSource dataSource, String beanName, String discoveredPool) {
        if (discoveredPool != null && !discoveredPool.isBlank()) {
            return discoveredPool;
        }
        return (beanName == null || beanName.isBlank()) ? dataSource.getClass().getSimpleName() : beanName;
    }

    private static boolean alreadyInstrumented(DataSource dataSource) {
        DataSource cursor = dataSource;
        Set<DataSource> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while (cursor != null && visited.add(cursor)) {
            if (cursor instanceof InstrumentedDataSource) {
                return true;
            }
            if (cursor instanceof DelegatingDataSource delegating) {
                cursor = delegating.getTargetDataSource();
            } else {
                return false;
            }
        }
        return false;
    }
}
