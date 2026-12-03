package com.eudistack.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.eudistack.observability.autoconfigure.ObservabilityAutoConfiguration;

import io.micrometer.registry.otlp.OtlpMeterRegistry;
import io.micrometer.registry.otlp.OtlpMetricsSender;
import io.opentelemetry.exporter.otlp.http.logs.OtlpHttpLogRecordExporter;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.exporter.otlp.logs.OtlpGrpcLogRecordExporter;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.autoconfigure.logging.OpenTelemetryLoggingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.logging.otlp.OtlpLoggingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.export.otlp.OtlpMetricsExportAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.observation.ObservationAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.opentelemetry.OpenTelemetryAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.otlp.OtlpTracingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** AC-09, AC-10, ES-03: each signal follows its variable, through one gRPC channel. */
class OtlpGrpcExportConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> new EudistackObservabilityEnvironmentPostProcessor()
                    .postProcessEnvironment(context.getEnvironment(), new SpringApplication()))
            .withConfiguration(AutoConfigurations.of(
                    ObservabilityAutoConfiguration.class,
                    ObservationAutoConfiguration.class,
                    MetricsAutoConfiguration.class,
                    OtlpMetricsExportAutoConfiguration.class,
                    OpenTelemetryAutoConfiguration.class,
                    MicrometerTracingAutoConfiguration.class,
                    OpenTelemetryTracingAutoConfiguration.class,
                    OtlpTracingAutoConfiguration.class,
                    OpenTelemetryLoggingAutoConfiguration.class,
                    OtlpLoggingAutoConfiguration.class));

    @Test
    void context_noVariable_exportsNothingAndOpensNoChannel() {
        // Act & Assert
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(OtlpGrpcChannel.class);
            assertThat(context).doesNotHaveBean(OtlpMeterRegistry.class);
            assertThat(context).doesNotHaveBean(OtlpGrpcSpanExporter.class);
            assertThat(context).doesNotHaveBean(OtlpHttpSpanExporter.class);
            assertThat(context).doesNotHaveBean(OtlpGrpcLogRecordExporter.class);
            assertThat(context).doesNotHaveBean(OtlpHttpLogRecordExporter.class);
            assertThat(context).hasSingleBean(TenantObservationFilter.class);
        });
    }

    @Test
    void context_onlyTracing_exportsOnlyTracesOverGrpc() {
        // Act & Assert
        runner.withPropertyValues("management.otlp.tracing.export.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(OtlpGrpcChannel.class);
            assertThat(context).hasSingleBean(OtlpGrpcSpanExporter.class);
            assertThat(context).doesNotHaveBean(OtlpHttpSpanExporter.class);
            assertThat(context).doesNotHaveBean(OtlpMeterRegistry.class);
            assertThat(context).doesNotHaveBean(OtlpGrpcLogRecordExporter.class);
        });
    }

    @Test
    void context_onlyMetrics_exportsOnlyMetricsThroughTheGrpcSender() {
        // Act & Assert
        runner.withPropertyValues("management.otlp.metrics.export.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(OtlpGrpcChannel.class);
            assertThat(context).hasSingleBean(OtlpMeterRegistry.class);
            assertThat(context.getBean(OtlpMetricsSender.class)).isInstanceOf(OtlpGrpcMetricsSender.class);
            assertThat(context).doesNotHaveBean(OtlpGrpcSpanExporter.class);
            assertThat(context).doesNotHaveBean(OtlpGrpcLogRecordExporter.class);
        });
    }

    @Test
    void context_onlyLogging_exportsOnlyLogsOverGrpc() {
        // Act & Assert
        runner.withPropertyValues("management.otlp.logging.export.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(OtlpGrpcChannel.class);
            assertThat(context).hasSingleBean(OtlpGrpcLogRecordExporter.class);
            assertThat(context).doesNotHaveBean(OtlpHttpLogRecordExporter.class);
            assertThat(context).doesNotHaveBean(OtlpMeterRegistry.class);
            assertThat(context).doesNotHaveBean(OtlpGrpcSpanExporter.class);
        });
    }

    @Test
    void context_legacyGrpcTracingVariable_turnsNothingOn() {
        // Act & Assert
        runner.withPropertyValues("management.otlp.grpc.tracing.enabled=true").run(context -> {
            assertThat(context).doesNotHaveBean(OtlpGrpcChannel.class);
            assertThat(context).doesNotHaveBean(OtlpGrpcSpanExporter.class);
        });
    }

    @Test
    void context_threeSignalsAndHttpsUrl_shareOneTlsChannelOnPort4317() {
        // Act & Assert
        runner.withPropertyValues("management.otlp.tracing.export.enabled=true",
                        "management.otlp.metrics.export.enabled=true",
                        "management.otlp.logging.export.enabled=true",
                        "OTEL_COLLECTOR_GRPC_URL=https://collector.internal")
                .run(context -> {
                    OtlpGrpcChannel channel = context.getBean(OtlpGrpcChannel.class);
                    assertThat(channel.tls()).isTrue();
                    assertThat(channel.endpoint().target()).isEqualTo("collector.internal:4317");
                    assertThat(channel.channel().authority()).isEqualTo("collector.internal:4317");
                });
    }

    @Test
    void context_noUrl_usesLocalPlaintextCollector() {
        // Act & Assert
        runner.withPropertyValues("management.otlp.tracing.export.enabled=true").run(context -> {
            OtlpGrpcChannel channel = context.getBean(OtlpGrpcChannel.class);
            assertThat(channel.tls()).isFalse();
            assertThat(channel.endpoint().target()).isEqualTo("127.0.0.1:4317");
        });
    }

    @Test
    void context_malformedUrl_failsNamingTheVariable() {
        // Act & Assert
        runner.withPropertyValues("management.otlp.tracing.export.enabled=true",
                        "OTEL_COLLECTOR_GRPC_URL=grpc://collector")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("OTEL_COLLECTOR_GRPC_URL"));
    }

    @Test
    void context_invalidExtraPattern_failsNamingThePropertyAndIndex() {
        // Act & Assert
        runner.withPropertyValues("eudistack.observability.mask.extra-patterns[0]=([unclosed")
                .run(context -> assertThat(context).getFailure().hasStackTraceContaining(
                        "eudistack.observability.mask.extra-patterns[0] is not a valid regular expression"));
    }

    @Test
    void context_extraPattern_reachesTheMask() {
        // Act & Assert
        try {
            runner.withPropertyValues("eudistack.observability.mask.extra-patterns[0]=EXP-[0-9]{6}")
                    .run(context -> assertThat(PersonalDataMask.apply("EXP-123456 x@y.es")).isEqualTo("*** ***"));
        } finally {
            PersonalDataMask.extraPatterns(java.util.List.of());
        }
    }

    @Test
    void context_closed_shutsTheChannelDown() {
        // Arrange
        OtlpGrpcChannel[] channel = new OtlpGrpcChannel[1];

        // Act
        runner.withPropertyValues("management.otlp.metrics.export.enabled=true")
                .run(context -> channel[0] = context.getBean(OtlpGrpcChannel.class));

        // Assert
        assertThat(channel[0].channel().isShutdown()).isTrue();
    }
}
