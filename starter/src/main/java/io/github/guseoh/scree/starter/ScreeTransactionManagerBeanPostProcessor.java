package io.github.guseoh.scree.starter;

import io.github.guseoh.scree.capture.CaptureTransactionListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.transaction.TransactionExecutionListener;

import java.util.Collection;
import java.util.Objects;

/**
 * Automatically attaches CaptureTransactionListener to any ConfigurableTransactionManager
 * (including JpaTransactionManager and JdbcTransactionManager) without replacing existing listeners.
 */
public final class ScreeTransactionManagerBeanPostProcessor implements BeanPostProcessor, Ordered {
    public static final int ORDER = Ordered.LOWEST_PRECEDENCE - 10;
    private static final Logger log = LoggerFactory.getLogger(ScreeTransactionManagerBeanPostProcessor.class);
    private static final String JPA_TX_MANAGER_CLASS = "org.springframework.orm.jpa.JpaTransactionManager";
    private static final String JDBC_TX_MANAGER_CLASS = "org.springframework.jdbc.support.JdbcTransactionManager";
    private static final String DS_TX_MANAGER_CLASS = "org.springframework.jdbc.datasource.DataSourceTransactionManager";

    private final ScreeSessionHolder sessionHolder;

    public ScreeTransactionManagerBeanPostProcessor(ScreeSessionHolder sessionHolder) {
        this.sessionHolder = Objects.requireNonNull(sessionHolder, "sessionHolder");
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (!(bean instanceof ConfigurableTransactionManager txManager)) {
            return bean;
        }
        try {
            Collection<TransactionExecutionListener> existing = txManager.getTransactionExecutionListeners();
            boolean alreadyAttached = existing != null && existing.stream()
                    .anyMatch(CaptureTransactionListener.class::isInstance);
            if (!alreadyAttached) {
                txManager.addListener(new CaptureTransactionListener(sessionHolder, detectManagerType(txManager.getClass())));
            }
        } catch (RuntimeException | LinkageError failure) {
            log.warn("Scree cannot observe transaction manager bean '{}' ({}). The application continues without it.",
                    beanName, failure.getClass().getName());
        }
        return bean;
    }

    static String detectManagerType(Class<?> type) {
        Class<?> cursor = type;
        while (cursor != null && cursor != Object.class) {
            String name = cursor.getName();
            if (JPA_TX_MANAGER_CLASS.equals(name)) {
                return "JPA";
            }
            if (JDBC_TX_MANAGER_CLASS.equals(name) || DS_TX_MANAGER_CLASS.equals(name)) {
                return "JDBC";
            }
            cursor = cursor.getSuperclass();
        }
        return type.getSimpleName();
    }
}
