package com.eudistack.tenancy.web;

import java.util.Set;

import javax.sql.DataSource;

import io.micrometer.observation.ObservationRegistry;
import net.ttddyy.observation.boot.autoconfigure.DataSourceProxyCreationStrategy;
import net.ttddyy.observation.tracing.DataSourceObservationListener;
import net.ttddyy.observation.tracing.JdbcObservationDocumentation;
import net.ttddyy.observation.tracing.QueryObservationConvention;
import net.ttddyy.observation.tracing.opentelemetry.OpenTelemetryQueryObservationConvention;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The JDBC query span (design AD-7), only when the service has a business {@link DataSource}: datasource-micrometer
 * wraps the {@link TenantAwareDataSource} once, from outside, and nothing else. The listener is fixed here, not by
 * properties: one span per statement, with the statement and its {@code ?} in {@code db.query.text}, never the bound
 * values, and no span for the connection or the reading of the result. The span carries {@code tenantDomain}; its
 * attributes go through the mask, and a failure is recorded without the message of the server
 * ({@link JdbcQueryObservationListener}).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(DataSourceObservationListener.class)
@ConditionalOnBean(DataSource.class)
public class JdbcObservationConfiguration {

    /** Only the tenant-aware business DataSource gets the proxy, and only once. */
    @Bean
    DataSourceProxyCreationStrategy tenantAwareDataSourceProxyCreationStrategy() {
        return (dataSource, beanName) -> dataSource instanceof TenantAwareDataSource;
    }

    @Bean
    DataSourceObservationListener dataSourceObservationListener(ObjectProvider<ObservationRegistry> registry,
            ObjectProvider<OpenTelemetryQueryObservationConvention> openTelemetry) {
        DataSourceObservationListener listener = new JdbcQueryObservationListener(registry::getObject);
        listener.setIncludeParameterValues(false);
        listener.setIncludeResultSetOperations(false);
        listener.setSupportedTypes(Set.of(JdbcObservationDocumentation.QUERY));
        QueryObservationConvention base = openTelemetry.getIfAvailable();
        if (base == null) {
            base = new QueryObservationConvention() {
            };
        }
        listener.setQueryObservationConvention(new TenantDomainQueryObservationConvention(base));
        return listener;
    }
}
