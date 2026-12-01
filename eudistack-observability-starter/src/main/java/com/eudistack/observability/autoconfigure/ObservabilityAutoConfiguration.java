package com.eudistack.observability.autoconfigure;

import com.eudistack.observability.MaskProperties;
import com.eudistack.observability.OtlpGrpcExportConfiguration;
import com.eudistack.observability.TenantObservationFilter;
import com.eudistack.observability.logging.OpenTelemetryAppenderInstaller;

import io.opentelemetry.api.OpenTelemetry;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

/**
 * The observability of the platform (design-sdk-observabilidad.md): OTLP gRPC export of the three signals, the
 * {@code tenant} tag of the root span and of its metric, the extra patterns of the mask and the connection of the
 * OTLP appender of {@code eudistack-logback-base.xml}. It runs before the OTLP auto-configurations of Spring Boot, so
 * their exporters back off in favour of the gRPC ones, and after the OpenTelemetry SDK, which the appender needs.
 */
@AutoConfiguration(
        afterName = "org.springframework.boot.actuate.autoconfigure.opentelemetry.OpenTelemetryAutoConfiguration",
        beforeName = {
            "org.springframework.boot.actuate.autoconfigure.metrics.export.otlp.OtlpMetricsExportAutoConfiguration",
            "org.springframework.boot.actuate.autoconfigure.tracing.otlp.OtlpTracingAutoConfiguration",
            "org.springframework.boot.actuate.autoconfigure.logging.otlp.OtlpLoggingAutoConfiguration",
        })
@EnableConfigurationProperties(MaskProperties.class)
@Import(OtlpGrpcExportConfiguration.class)
public class ObservabilityAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    TenantObservationFilter tenantObservationFilter() {
        return new TenantObservationFilter();
    }

    @Bean
    InitializingBean eudistackPersonalDataMaskPatterns(MaskProperties mask) {
        return mask::apply;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "ch.qos.logback.classic.LoggerContext")
    @ConditionalOnBean(OpenTelemetry.class)
    static class LogbackConfiguration {

        @Bean
        OpenTelemetryAppenderInstaller openTelemetryAppenderInstaller(OpenTelemetry openTelemetry,
                                                                      Environment environment) {
            boolean enabled = environment.getProperty(OtlpGrpcExportConfiguration.LOGGING, Boolean.class, false);
            return new OpenTelemetryAppenderInstaller(openTelemetry, enabled);
        }
    }
}
