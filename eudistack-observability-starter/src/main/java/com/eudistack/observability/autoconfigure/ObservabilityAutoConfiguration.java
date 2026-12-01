package com.eudistack.observability.autoconfigure;

import com.eudistack.observability.OtlpGrpcExportConfiguration;
import com.eudistack.observability.TenantObservationFilter;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * The observability of the platform (design-sdk-observabilidad.md): OTLP gRPC export of the three signals and the
 * {@code tenant} tag of the root span and of its metric. It runs before the OTLP auto-configurations of Spring Boot, so
 * their exporters and meter registry back off in favour of the gRPC ones.
 */
@AutoConfiguration(beforeName = {
        "org.springframework.boot.actuate.autoconfigure.metrics.export.otlp.OtlpMetricsExportAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.tracing.otlp.OtlpTracingAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.logging.otlp.OtlpLoggingAutoConfiguration",
})
@Import(OtlpGrpcExportConfiguration.class)
public class ObservabilityAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    TenantObservationFilter tenantObservationFilter() {
        return new TenantObservationFilter();
    }
}
