package com.eudistack.tenancy.webflux.autoconfigure;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.webflux.R2dbcActiveTenantRegistry;
import com.eudistack.tenancy.webflux.ReactiveActiveTenantRegistry;
import com.eudistack.tenancy.webflux.TenantAwareConnectionFactory;
import com.eudistack.tenancy.webflux.TenantDomainWebFilter;

import io.micrometer.context.ContextRegistry;
import io.r2dbc.spi.ConnectionFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * WebFlux/R2DBC tenancy: every {@link ConnectionFactory} bean is wrapped in a {@link TenantAwareConnectionFactory},
 * the tenant of the Reactor Context is propagated to the MDC under {@code tenantDomain}, and in a reactive web
 * application the {@link TenantDomainWebFilter} is registered.
 */
@AutoConfiguration(after = TenancyCoreAutoConfiguration.class,
        afterName = "org.springframework.boot.autoconfigure.r2dbc.R2dbcAutoConfiguration")
public class WebFluxTenancyAutoConfiguration {

    /** Default order of the filter: early, before Spring Security ({@code -100}). */
    public static final int DEFAULT_FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    static {
        // With automatic context propagation (spring.reactor.context-propagation=auto) the MDC follows the context.
        ContextRegistry.getInstance().registerThreadLocalAccessor(TenantContextKeys.TENANT,
                () -> MDC.get(TenantContextKeys.TENANT),
                value -> MDC.put(TenantContextKeys.TENANT, value),
                () -> MDC.remove(TenantContextKeys.TENANT));
    }

    @Bean
    static BeanPostProcessor tenantAwareConnectionFactoryPostProcessor(
            ObjectProvider<EudistackTenancyProperties> tenancy) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof ConnectionFactory factory && !(bean instanceof TenantAwareConnectionFactory)) {
                    EudistackTenancyProperties properties = tenancy.getObject();
                    properties.validate();
                    return new TenantAwareConnectionFactory(factory, properties);
                }
                return bean;
            }
        };
    }

    @Bean
    @ConditionalOnBean(ConnectionFactory.class)
    @ConditionalOnMissingBean
    ReactiveActiveTenantRegistry r2dbcActiveTenantRegistry(ConnectionFactory connectionFactory) {
        return new R2dbcActiveTenantRegistry(connectionFactory);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
    static class FilterConfiguration {

        // Nested configurations are evaluated before the beans of the enclosing class: the condition is on the
        // ConnectionFactory the registry reads, which already exists here, not on the registry itself.
        @Bean
        @ConditionalOnBean(ConnectionFactory.class)
        @ConditionalOnMissingBean
        TenantDomainWebFilter tenantDomainWebFilter(EudistackTenancyProperties tenancy,
                                                    ReactiveActiveTenantRegistry registry) {
            Integer order = tenancy.getFilterOrder();
            return new TenantDomainWebFilter(tenancy, registry, order != null ? order : DEFAULT_FILTER_ORDER);
        }
    }
}
