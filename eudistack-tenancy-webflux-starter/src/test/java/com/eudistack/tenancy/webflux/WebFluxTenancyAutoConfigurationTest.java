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
        // Act & Assert
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_issuer")
                .run(context -> {
                    // Design AD-7: the bean is the observation proxy, with the tenancy below it.
                    assertThat(((io.r2dbc.spi.Wrapped<?>) context.getBean(ConnectionFactory.class)).unwrap())
                            .isInstanceOf(TenantAwareConnectionFactory.class);
                    assertThat(context).hasSingleBean(ReactiveActiveTenantRegistry.class);
                    assertThat(context).hasSingleBean(ReactorTenantPropagation.class);
                    assertThat(context.getBean(TenantDomainWebFilter.class).getOrder())
                            .isEqualTo(TenantDomainWebFilter.ORDER);
                });
    }

    @Test
    void autoConfiguration_filterProperties_reachTheFilter() {
        // Act & Assert
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_business_wallet",
                        "eudistack.tenancy.validate-registry=false", "eudistack.tenancy.exclude-paths=/public/**")
                .run(context -> {
                    com.eudistack.tenancy.EudistackTenancyProperties tenancy =
                            context.getBean(com.eudistack.tenancy.EudistackTenancyProperties.class);
                    assertThat(tenancy.validateRegistry()).isFalse();
                    assertThat(tenancy.excludePaths()).containsExactly("/public/**");
                    assertThat(context.getBean(TenantDomainWebFilter.class).getOrder())
                            .isEqualTo(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 10);
                });
    }

    @Test
    void autoConfiguration_noWebApplication_onlyWrapsFactory() {
        // Act & Assert
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_issuer")
                .run(context -> {
                    // Design AD-7: the bean is the observation proxy, with the tenancy below it.
                    assertThat(((io.r2dbc.spi.Wrapped<?>) context.getBean(ConnectionFactory.class)).unwrap())
                            .isInstanceOf(TenantAwareConnectionFactory.class);
                    assertThat(context).doesNotHaveBean(TenantDomainWebFilter.class);
                });
    }

    @Test
    void autoConfiguration_noSchemaModel_failsToStart() {
        // Act & Assert
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void autoConfiguration_noConnectionFactory_registersNothing() {
        // Act & Assert
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(ReactiveActiveTenantRegistry.class);
                    assertThat(context).doesNotHaveBean(TenantDomainWebFilter.class);
                });
    }

    // EC-03, EC-04
    @Test
    void autoConfiguration_connectionFactory_isObservedOutsideTheTenancyOnce() {
        // Act & Assert
        new ApplicationContextRunner()
                .withConfiguration(CONFIGURATIONS)
                .withBean("connectionFactory", ConnectionFactory.class, () -> mock(ConnectionFactory.class))
                .withPropertyValues("eudistack.tenancy.schema-suffix=_issuer")
                .run(context -> {
                    ConnectionFactory bean = context.getBean(ConnectionFactory.class);
                    assertThat(bean).isNotInstanceOf(TenantAwareConnectionFactory.class)
                            .isInstanceOf(io.r2dbc.spi.Wrapped.class);
                    assertThat(((io.r2dbc.spi.Wrapped<?>) bean).unwrap())
                            .isInstanceOf(TenantAwareConnectionFactory.class);
                });
    }
}
