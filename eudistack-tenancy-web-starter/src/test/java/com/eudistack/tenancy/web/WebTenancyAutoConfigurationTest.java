package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import javax.sql.DataSource;

import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.web.autoconfigure.WebTenancyAutoConfiguration;

import org.junit.jupiter.api.Test;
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
                    assertThat(tenancy.isValidateRegistry()).isFalse();
                    assertThat(tenancy.getExcludePaths()).containsExactly("/public/**");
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
}
