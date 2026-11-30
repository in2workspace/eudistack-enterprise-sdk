package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThat;

import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class TenancyCoreAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TenancyCoreAutoConfiguration.class));

    @Test
    void autoConfiguration_noSchemaModel_bindsPropertiesWithoutMigrator() {
        // Act & Assert
        runner.run(context -> {
            assertThat(context).hasSingleBean(EudistackTenancyProperties.class);
            assertThat(context).doesNotHaveBean(TenantSchemaFlywayMigrator.class);
        });
    }

    @Test
    void autoConfiguration_schemaSuffix_createsTheMigrator() {
        // Act & Assert
        runner.withPropertyValues("eudistack.tenancy.schema-suffix=_issuer")
                .run(context -> {
                    assertThat(context).hasSingleBean(TenantSchemaFlywayMigrator.class);
                    assertThat(context.getBean(EudistackTenancyProperties.class).getSchemaSuffix())
                            .isEqualTo("_issuer");
                });
    }

    @Test
    void autoConfiguration_schemaOverride_createsTheMigrator() {
        // Act & Assert
        runner.withPropertyValues("eudistack.tenancy.fixed-tenant=cgcom",
                        "eudistack.tenancy.schema-override=cgcom_adapter")
                .run(context -> assertThat(context).hasSingleBean(TenantSchemaFlywayMigrator.class));
    }

    @Test
    void autoConfiguration_invalidSchemaModel_failsToStart() {
        // Act & Assert
        runner.withPropertyValues("eudistack.tenancy.schema-override=cgcom_adapter")
                .run(context -> assertThat(context).hasFailed());
    }
}
