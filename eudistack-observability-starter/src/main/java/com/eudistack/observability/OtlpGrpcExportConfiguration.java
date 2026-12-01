package com.eudistack.observability;

import io.micrometer.registry.otlp.OtlpMetricsSender;
import io.opentelemetry.exporter.otlp.logs.OtlpGrpcLogRecordExporter;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * The OTLP gRPC export of the three signals (design AD-3): one channel to {@code OTEL_COLLECTOR_GRPC_URL}, opened only
 * when a signal is on and closed with the context. Each signal follows its {@code management.otlp.*.export.enabled}
 * property, off by default. The exporters replace those of Spring Boot, which would open their own connections, and
 * the metrics sender replaces the HTTP one of Micrometer's OTLP registry. The endpoint is also set on the exporters:
 * if a service brings the OkHttp sender back, the destination is still the same.
 */
@Configuration(proxyBeanMethods = false)
public class OtlpGrpcExportConfiguration {

    static final String TRACING = "management.otlp.tracing.export.enabled";
    static final String METRICS = "management.otlp.metrics.export.enabled";
    public static final String LOGGING = "management.otlp.logging.export.enabled";

    @Bean
    @Conditional(AnySignalEnabled.class)
    OtlpGrpcChannel otlpGrpcChannel(Environment environment) {
        return new OtlpGrpcChannel(OtlpGrpcEndpoint.parse(environment.getProperty(OtlpGrpcEndpoint.VARIABLE)));
    }

    @Bean
    @ConditionalOnProperty(name = METRICS, havingValue = "true")
    OtlpMetricsSender otlpGrpcMetricsSender(OtlpGrpcChannel channel) {
        // Spring Boot builds its OtlpMeterRegistry (step, resource attributes, virtual threads) with this sender.
        return new OtlpGrpcMetricsSender(channel);
    }

    @Bean
    @ConditionalOnProperty(name = TRACING, havingValue = "true")
    @SuppressWarnings("deprecation") // setChannel is the only way to share the managed channel of the SDK.
    OtlpGrpcSpanExporter otlpGrpcSpanExporter(OtlpGrpcChannel channel) {
        return OtlpGrpcSpanExporter.builder()
                .setEndpoint(channel.endpoint().url())
                .setChannel(channel.channel())
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = LOGGING, havingValue = "true")
    @SuppressWarnings("deprecation") // See otlpGrpcSpanExporter.
    OtlpGrpcLogRecordExporter otlpGrpcLogRecordExporter(OtlpGrpcChannel channel) {
        return OtlpGrpcLogRecordExporter.builder()
                .setEndpoint(channel.endpoint().url())
                .setChannel(channel.channel())
                .build();
    }

    /** True when at least one of the three signals is on. */
    static final class AnySignalEnabled extends AnyNestedCondition {

        AnySignalEnabled() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(name = TRACING, havingValue = "true")
        static final class Tracing {
        }

        @ConditionalOnProperty(name = METRICS, havingValue = "true")
        static final class Metrics {
        }

        @ConditionalOnProperty(name = LOGGING, havingValue = "true")
        static final class Logging {
        }
    }
}
