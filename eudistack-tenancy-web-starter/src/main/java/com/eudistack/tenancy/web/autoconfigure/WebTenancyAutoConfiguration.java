package com.eudistack.tenancy.web.autoconfigure;


import javax.sql.DataSource;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.web.ActiveTenantRegistry;
import com.eudistack.tenancy.web.ContextPropagatingExecutorPostProcessor;
import com.eudistack.tenancy.web.JdbcActiveTenantRegistry;
import com.eudistack.tenancy.web.JdbcObservationConfiguration;
import com.eudistack.tenancy.web.TenantAwareDataSource;
import com.eudistack.tenancy.web.TenantDomainFilter;

import net.ttddyy.dsproxy.proxy.ProxyJdbcObject;
import net.ttddyy.dsproxy.support.ProxyDataSource;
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
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;

/**
 * Servlet/JDBC tenancy: every {@link DataSource} bean is wrapped in a {@link TenantAwareDataSource}, every
 * {@link java.util.concurrent.Executor} bean propagates the context of the sender to its tasks, the business
 * DataSource gets the JDBC query span from outside ({@link JdbcObservationConfiguration}), and in a Servlet web
 * application the {@link TenantDomainFilter} is registered.
 */
@AutoConfiguration(after = TenancyCoreAutoConfiguration.class,
        afterName = "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
        beforeName = "net.ttddyy.observation.boot.autoconfigure.DataSourceObservationAutoConfiguration")
@Import(JdbcObservationConfiguration.class)
public class WebTenancyAutoConfiguration {

    /** Order of the filter (design 1.3, §5.2): before Spring Security, so the token and the log see the tenant. */
    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    // Declared with its own type: Spring sorts post-processors by the declared type of the @Bean method.
    @Bean
    static TenantAwareDataSourcePostProcessor tenantAwareDataSourcePostProcessor(ObjectProvider<EudistackTenancyProperties> tenancy) {
        return new TenantAwareDataSourcePostProcessor(tenancy);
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

    /**
     * Wraps every DataSource bean in a {@link TenantAwareDataSource}. It is ordered, so it runs before the
     * un-ordered post-processor of datasource-micrometer and the observation proxy ends up outside (design AD-7). A
     * bean that already wraps a {@link TenantAwareDataSource}, such as that proxy, is not wrapped again (EC-03).
     */
    static final class TenantAwareDataSourcePostProcessor implements BeanPostProcessor, Ordered {

        private final ObjectProvider<EudistackTenancyProperties> tenancy;

        TenantAwareDataSourcePostProcessor(ObjectProvider<EudistackTenancyProperties> tenancy) {
            this.tenancy = tenancy;
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (bean instanceof DataSource dataSource && !wrapsTenancy(dataSource)) {
                EudistackTenancyProperties properties = tenancy.getObject();
                properties.validate();
                return new TenantAwareDataSource(dataSource, properties);
            }
            return bean;
        }

        /*
         * Only the tenancy itself, or the observation proxy straight over it, is left as it is. isWrapperFor is not
         * asked: on an AbstractRoutingDataSource it only looks at the default target, and the other targets would
         * run without SET LOCAL (review EUD-379 W4).
         */
        private static boolean wrapsTenancy(DataSource dataSource) {
            return dataSource instanceof TenantAwareDataSource
                    || dataSource instanceof ProxyJdbcObject proxy && proxy.getTarget() instanceof TenantAwareDataSource
                    || dataSource instanceof ProxyDataSource proxy
                            && proxy.getDataSource() instanceof TenantAwareDataSource;
        }
    }
}
