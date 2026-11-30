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
    void wrapsTheConnectionFactoryAndRegistersTheFilterInAReactiveApplication() {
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
    void theFilterOrderIsConfigurable() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_business_wallet",
                        "eudistack.tenancy.filter-order=-200")
                .run(context -> assertThat(context.getBean(TenantDomainWebFilter.class).getOrder()).isEqualTo(-200));
    }

    @Test
    void outsideAWebApplicationOnlyWrapsTheConnectionFactory() {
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
    void doesNotStartWithoutASchemaModel() {
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void withoutConnectionFactoryThereIsNothingToWrapNorFilter() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(ReactiveActiveTenantRegistry.class);
                    assertThat(context).doesNotHaveBean(TenantDomainWebFilter.class);
                });
    }
}
