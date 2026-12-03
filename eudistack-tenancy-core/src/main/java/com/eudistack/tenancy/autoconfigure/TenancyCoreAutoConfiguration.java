package com.eudistack.tenancy.autoconfigure;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantSchemaFlywayMigrator;

import org.flywaydb.core.Flyway;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.flyway.FlywayProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ConfigurationCondition;

/**
 * Tenancy properties and, when the service declares its schema model, the tenant schema migrator.
 */
@AutoConfiguration
@EnableConfigurationProperties(EudistackTenancyProperties.class)
public class TenancyCoreAutoConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(Flyway.class)
    @Conditional(SchemaModelDeclared.class)
    @EnableConfigurationProperties(FlywayProperties.class)
    static class MigratorConfiguration {

        @Bean
        @ConditionalOnMissingBean
        TenantSchemaFlywayMigrator tenantSchemaFlywayMigrator(FlywayProperties flywayProperties,
                                                              EudistackTenancyProperties tenancy) {
            tenancy.validate();
            return new TenantSchemaFlywayMigrator(flywayProperties, tenancy);
        }
    }

    /** {@code eudistack.tenancy.schema-suffix} or {@code eudistack.tenancy.schema-override} is set. */
    static final class SchemaModelDeclared extends AnyNestedCondition {

        SchemaModelDeclared() {
            super(ConfigurationCondition.ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(prefix = "eudistack.tenancy", name = "schema-suffix")
        static final class Suffix {
        }

        @ConditionalOnProperty(prefix = "eudistack.tenancy", name = "schema-override")
        static final class Override {
        }
    }
}
