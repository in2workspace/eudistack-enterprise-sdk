package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.webflux.autoconfigure.WebFluxTenancyAutoConfiguration;

import io.r2dbc.spi.ConnectionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;

class WebFluxTenancyAutoConfigurationTest {

    private static final AutoConfigurations CONFIGURATIONS =
            AutoConfigurations.of(TenancyCoreAutoConfiguration.class, WebFluxTenancyAutoConfiguration.class);

    @Test
    void autoConfiguration_reactiveApplication_wrapsFactoryAndRegistersFilter() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_issuer")
                .run(context -> {
                    assertThat(context.getBean(ConnectionFactory.class))
                            .isInstanceOf(TenantAwareConnectionFactory.class);
                    assertThat(context).hasSingleBean(ReactiveActiveTenantRegistry.class);
                    assertThat(context.getBean(TenantDomainWebFilter.class).getOrder())
                            .isEqualTo(WebFluxTenancyAutoConfiguration.DEFAULT_FILTER_ORDER);
                });
    }

    @Test
    void autoConfiguration_filterOrderProperty_setsTheOrder() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_business_wallet",
                        "eudistack.tenancy.filter-order=-200")
                .run(context -> assertThat(context.getBean(TenantDomainWebFilter.class).getOrder()).isEqualTo(-200));
    }

    @Test
    void autoConfiguration_noWebApplication_onlyWrapsFactory() {
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_issuer")
                .run(context -> {
                    assertThat(context.getBean(ConnectionFactory.class))
                            .isInstanceOf(TenantAwareConnectionFactory.class);
                    assertThat(context).doesNotHaveBean(TenantDomainWebFilter.class);
                });
    }

    @Test
    void autoConfiguration_noSchemaModel_failsToStart() {
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void autoConfiguration_noConnectionFactory_registersNothing() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(ReactiveActiveTenantRegistry.class);
                    assertThat(context).doesNotHaveBean(TenantDomainWebFilter.class);
                });
    }
}
