package com.eudistack.tenancy.web.autoconfigure;

import javax.sql.DataSource;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.web.ActiveTenantRegistry;
import com.eudistack.tenancy.web.ContextPropagatingExecutorPostProcessor;
import com.eudistack.tenancy.web.JdbcActiveTenantRegistry;
import com.eudistack.tenancy.web.TenantAwareDataSource;
import com.eudistack.tenancy.web.TenantDomainFilter;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Servlet/JDBC tenancy: every {@link DataSource} bean is wrapped in a {@link TenantAwareDataSource}, every
 * {@link java.util.concurrent.Executor} bean propagates the context of the sender to its tasks, and in a Servlet web
 * application the {@link TenantDomainFilter} is registered.
 */
@AutoConfiguration(after = TenancyCoreAutoConfiguration.class,
        afterName = "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration")
public class WebTenancyAutoConfiguration {

    /** Order of the filter (design 1.3, §5.2): before Spring Security, so the token and the log see the tenant. */
    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    @Bean
    static BeanPostProcessor tenantAwareDataSourcePostProcessor(ObjectProvider<EudistackTenancyProperties> tenancy) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof DataSource dataSource && !(bean instanceof TenantAwareDataSource)) {
                    EudistackTenancyProperties properties = tenancy.getObject();
                    properties.validate();
                    return new TenantAwareDataSource(dataSource, properties);
                }
                return bean;
            }
        };
    }

    /** Design AD-6: every Executor bean carries the trace, the MDC and the tenant of the sender to its tasks. */
    @Bean
    @ConditionalOnMissingBean
    static ContextPropagatingExecutorPostProcessor contextPropagatingExecutorPostProcessor() {
        return new ContextPropagatingExecutorPostProcessor();
    }

    @Bean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnMissingBean
    ActiveTenantRegistry jdbcActiveTenantRegistry(DataSource dataSource) {
        return new JdbcActiveTenantRegistry(dataSource);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "jakarta.servlet.Filter")
    static class FilterConfiguration {

        // Nested configurations are evaluated before the beans of the enclosing class: the condition is on the
        // DataSource the registry reads, which already exists here, not on the registry itself.
        @Bean
        @ConditionalOnBean(DataSource.class)
        @ConditionalOnMissingBean(TenantDomainFilter.class)
        FilterRegistrationBean<TenantDomainFilter> tenantDomainFilter(EudistackTenancyProperties tenancy,
                                                                      ActiveTenantRegistry registry) {
            FilterRegistrationBean<TenantDomainFilter> registration =
                    new FilterRegistrationBean<>(new TenantDomainFilter(tenancy, registry));
            registration.setOrder(FILTER_ORDER);
            return registration;
        }
    }
}
