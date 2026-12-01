package com.eudistack.tenancy.webflux.autoconfigure;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.webflux.ObservingConnectionFactoryPostProcessor;
import com.eudistack.tenancy.webflux.R2dbcActiveTenantRegistry;
import com.eudistack.tenancy.webflux.ReactiveActiveTenantRegistry;
import com.eudistack.tenancy.webflux.ReactorTenantPropagation;
import com.eudistack.tenancy.webflux.TenantAwareConnectionFactory;
import com.eudistack.tenancy.webflux.TenantDomainWebFilter;

import io.micrometer.observation.ObservationRegistry;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Wrapped;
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
 * the Reactor Context follows the request across schedulers with the tenant in the MDC under {@code tenantDomain}
 * ({@link ReactorTenantPropagation}), the business factory gets the R2DBC query span from outside
 * ({@link ObservingConnectionFactoryPostProcessor}), and in a reactive web application the
 * {@link TenantDomainWebFilter} is registered. Spring Boot's own R2DBC observation is left out by
 * {@link R2dbcObservationImportFilter}, so a statement has one span.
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

    // Declared with its own type: Spring sorts post-processors by the declared type of the @Bean method.
    @Bean
    static TenantAwareConnectionFactoryPostProcessor tenantAwareConnectionFactoryPostProcessor(
            ObjectProvider<EudistackTenancyProperties> tenancy) {
        return new TenantAwareConnectionFactoryPostProcessor(tenancy);
    }

    /** Design AD-7: the R2DBC query span, from outside the tenancy. */
    @Bean
    static ObservingConnectionFactoryPostProcessor observingConnectionFactoryPostProcessor(
            ObjectProvider<ObservationRegistry> registry) {
        return new ObservingConnectionFactoryPostProcessor(registry);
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

    /**
     * Wraps every ConnectionFactory bean in a {@link TenantAwareConnectionFactory}. It runs first, so the
     * observation proxy ends up outside, and it does not wrap a factory that already wraps a
     * {@link TenantAwareConnectionFactory}, such as that proxy (EC-03).
     */
    static final class TenantAwareConnectionFactoryPostProcessor implements BeanPostProcessor, Ordered {

        private static final int MAX_WRAPPERS = 8;

        private final ObjectProvider<EudistackTenancyProperties> tenancy;

        TenantAwareConnectionFactoryPostProcessor(ObjectProvider<EudistackTenancyProperties> tenancy) {
            this.tenancy = tenancy;
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (bean instanceof ConnectionFactory factory && !wrapsTenancy(factory)) {
                EudistackTenancyProperties properties = tenancy.getObject();
                properties.validate();
                return new TenantAwareConnectionFactory(factory, properties);
            }
            return bean;
        }

        private static boolean wrapsTenancy(ConnectionFactory factory) {
            Object current = factory;
            for (int i = 0; i < MAX_WRAPPERS && current != null; i++) {
                if (current instanceof TenantAwareConnectionFactory) {
                    return true;
                }
                current = current instanceof Wrapped<?> wrapped ? wrapped.unwrap() : null;
            }
            return false;
        }
    }
}
