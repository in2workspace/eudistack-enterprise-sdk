package com.eudistack.tenancy.webflux.autoconfigure;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.webflux.R2dbcActiveTenantRegistry;
import com.eudistack.tenancy.webflux.ReactiveActiveTenantRegistry;
import com.eudistack.tenancy.webflux.ReactorTenantPropagation;
import com.eudistack.tenancy.webflux.TenantAwareConnectionFactory;
import com.eudistack.tenancy.webflux.TenantDomainWebFilter;

import io.r2dbc.spi.ConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * WebFlux/R2DBC tenancy: every {@link ConnectionFactory} bean is wrapped in a {@link TenantAwareConnectionFactory},
 * the Reactor Context follows the request across schedulers with the tenant in the MDC under {@code tenantDomain}
 * ({@link ReactorTenantPropagation}), and in a reactive web application the {@link TenantDomainWebFilter} is
 * registered.
 */
@AutoConfiguration(after = TenancyCoreAutoConfiguration.class,
        afterName = "org.springframework.boot.autoconfigure.r2dbc.R2dbcAutoConfiguration")
public class WebFluxTenancyAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    static ReactorTenantPropagation reactorTenantPropagation() {
        // Static, and so before any other bean: the hook is on before the first Mono of the context is assembled.
        ReactorTenantPropagation propagation = new ReactorTenantPropagation();
        propagation.afterPropertiesSet();
        return propagation;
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
            return new TenantDomainWebFilter(tenancy, registry);
        }
    }
}
