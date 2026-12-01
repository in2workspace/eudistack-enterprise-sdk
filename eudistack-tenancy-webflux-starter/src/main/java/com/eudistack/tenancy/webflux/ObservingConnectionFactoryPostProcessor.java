package com.eudistack.tenancy.webflux;

import io.micrometer.observation.ObservationRegistry;
import io.r2dbc.proxy.ProxyConnectionFactory;
import io.r2dbc.spi.ConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.Ordered;

/**
 * Wraps the tenant-aware business {@link ConnectionFactory} with r2dbc-proxy and the
 * {@link TenantQueryObservationListener} (design AD-7): the proxy is what the repositories see, the
 * {@link TenantAwareConnectionFactory} is below it and the pool below that. It runs after the tenancy post-processor
 * and only wraps a {@link TenantAwareConnectionFactory}, so a factory is observed once and never from inside the
 * tenancy. Flyway does not use this bean.
 */
public final class ObservingConnectionFactoryPostProcessor implements BeanPostProcessor, Ordered {

    private final ObjectProvider<ObservationRegistry> registry;

    public ObservingConnectionFactoryPostProcessor(ObjectProvider<ObservationRegistry> registry) {
        this.registry = registry;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!(bean instanceof TenantAwareConnectionFactory factory)) {
            return bean;
        }
        ObservationRegistry observations = registry.getIfAvailable(() -> ObservationRegistry.NOOP);
        return ProxyConnectionFactory.builder(factory)
                .listener(new TenantQueryObservationListener(observations, factory))
                .build();
    }
}
