package com.mint.integration;

import net.ttddyy.dsproxy.support.ProxyDataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import javax.sql.DataSource;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Wraps the application DataSource with datasource-proxy and counts every executed SQL statement
 * and every connection checkout, so tests can prove a code path never touches PostgreSQL.
 */
@TestConfiguration(proxyBeanMethods = false)
public class QueryCounter {

    private static final AtomicLong QUERIES = new AtomicLong();
    private static final AtomicLong CONNECTIONS = new AtomicLong();

    public static void reset() {
        QUERIES.set(0);
        CONNECTIONS.set(0);
    }

    public static long queries() {
        return QUERIES.get();
    }

    public static long connections() {
        return CONNECTIONS.get();
    }

    @Bean
    static BeanPostProcessor queryCountingDataSourcePostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof DataSource dataSource && !(bean instanceof ProxyDataSource)) {
                    return ProxyDataSourceBuilder.create(dataSource)
                            .name("query-counter")
                            .afterQuery((execInfo, queries) -> QUERIES.addAndGet(queries.size()))
                            .afterMethod(context -> {
                                if ("getConnection".equals(context.getMethod().getName())
                                        && context.getTarget() instanceof DataSource) {
                                    CONNECTIONS.incrementAndGet();
                                }
                            })
                            .build();
                }
                return bean;
            }
        };
    }
}
