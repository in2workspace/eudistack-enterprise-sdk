package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import javax.sql.DataSource;

import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.testing.TenancyProperties;
import com.eudistack.tenancy.web.autoconfigure.WebTenancyAutoConfiguration;

import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

class WebTenancyAutoConfigurationTest {

    private static final AutoConfigurations CONFIGURATIONS =
            AutoConfigurations.of(TenancyCoreAutoConfiguration.class, WebTenancyAutoConfiguration.class);

    @Test
    void autoConfiguration_servletApplication_wrapsDataSourceAndRegistersFilter() {
        // Act & Assert
        new WebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("dataSource", DataSource.class, () -> mock(DataSource.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_verifier")
                .run(context -> {
                    assertThat(context.getBean(DataSource.class)).isInstanceOf(TenantAwareDataSource.class);
                    assertThat(context).hasSingleBean(ActiveTenantRegistry.class);
                    FilterRegistrationBean<?> registration = context.getBean(FilterRegistrationBean.class);
                    assertThat(registration.getFilter()).isInstanceOf(TenantDomainFilter.class);
                    assertThat(registration.getOrder()).isEqualTo(WebTenancyAutoConfiguration.FILTER_ORDER);
                });
    }

    @Test
    void autoConfiguration_filterProperties_reachTheFilter() {
        // Act & Assert
        new WebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("dataSource", DataSource.class, () -> mock(DataSource.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_verifier",
                        "eudistack.tenancy.validate-registry=false", "eudistack.tenancy.exclude-paths=/public/**")
                .run(context -> {
                    com.eudistack.tenancy.EudistackTenancyProperties tenancy =
                            context.getBean(com.eudistack.tenancy.EudistackTenancyProperties.class);
                    assertThat(tenancy.validateRegistry()).isFalse();
                    assertThat(tenancy.excludePaths()).containsExactly("/public/**");
                    assertThat(context.getBean(FilterRegistrationBean.class).getOrder())
                            .isEqualTo(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 10);
                });
    }

    @Test
    void autoConfiguration_noWebApplication_onlyWrapsDataSource() {
        // Act & Assert
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("dataSource", DataSource.class, () -> mock(DataSource.class))
                .withPropertyValues("eudistack.tenancy.fixed-tenant=cgcom",
                        "eudistack.tenancy.schema-override=cgcom_adapter")
                .run(context -> {
                    assertThat(context.getBean(DataSource.class)).isInstanceOf(TenantAwareDataSource.class);
                    assertThat(context).doesNotHaveBean(FilterRegistrationBean.class);
                });
    }

    @Test
    void autoConfiguration_noSchemaModel_failsToStart() {
        // Act & Assert
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("dataSource", DataSource.class, () -> mock(DataSource.class))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void autoConfiguration_noDataSource_registersNothing() {
        // Act & Assert
        new WebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(ActiveTenantRegistry.class);
                    assertThat(context).doesNotHaveBean(FilterRegistrationBean.class);
                });
    }

    // EC-05
    @Test
    void autoConfiguration_noDataSource_registersNoJdbcObservation() {
        // Act & Assert
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(JdbcObservationConfiguration.class);
                });
    }

    @Test
    void autoConfiguration_dataSource_registersTheJdbcObservation() {
        // Act & Assert
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("dataSource", DataSource.class, () -> mock(DataSource.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_verifier")
                .run(context -> {
                    assertThat(context).hasSingleBean(JdbcObservationConfiguration.class);
                    assertThat(context.getBean(net.ttddyy.observation.boot.autoconfigure
                            .DataSourceProxyCreationStrategy.class)
                            .shouldCreateProxy(context.getBean(DataSource.class), "dataSource")).isTrue();
                    assertThat(context.getBean(net.ttddyy.observation.boot.autoconfigure
                            .DataSourceProxyCreationStrategy.class)
                            .shouldCreateProxy(mock(DataSource.class), "other")).isFalse();
                });
    }

    // EC-03
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void autoConfiguration_observationProxyOverTenancy_isNotWrappedAgain(boolean jdkProxy) {
        // Arrange: the observation proxy the service built itself around the SDK's TenantAwareDataSource.
        TenantAwareDataSource tenancy = new TenantAwareDataSource(mock(DataSource.class),
                TenancyProperties.multiTenant("_verifier"));
        ProxyDataSourceBuilder builder = ProxyDataSourceBuilder.create(tenancy);
        DataSource proxy = jdkProxy ? builder.buildProxy() : builder.build();

        // Act & Assert
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("dataSource", DataSource.class, () -> proxy)
                .withPropertyValues("eudistack.tenancy.schema-suffix=_verifier")
                .run(context -> assertThat(context.getBean(DataSource.class)).isSameAs(proxy));
    }

    // EC-03: only the SDK's wrappers count; a routing DataSource whose default target is tenant-aware is wrapped,
    // or its other targets would run without SET LOCAL (review EUD-379 W4).
    @Test
    void autoConfiguration_routingDataSourceWithATenantAwareDefault_isWrapped() throws Exception {
        // Arrange
        DataSource routing = mock(DataSource.class);
        org.mockito.Mockito.when(routing.isWrapperFor(TenantAwareDataSource.class)).thenReturn(true);

        // Act & Assert
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("dataSource", DataSource.class, () -> routing)
                .withPropertyValues("eudistack.tenancy.schema-suffix=_verifier")
                .run(context -> assertThat(context.getBean(DataSource.class)).isNotSameAs(routing)
                        .isInstanceOfAny(TenantAwareDataSource.class, net.ttddyy.dsproxy.proxy.ProxyJdbcObject.class));
    }

    @Test
    void autoConfiguration_tenancyPostProcessor_runsBeforeUnorderedOnes() {
        // Act & Assert
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .run(context -> assertThat(context.getBeanFactory()
                        .isTypeMatch("tenantAwareDataSourcePostProcessor", org.springframework.core.Ordered.class))
                        .isTrue());
    }
}
