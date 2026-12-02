package com.eudistack.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.TrustManagerFactory;

import com.eudistack.observability.autoconfigure.ObservabilityAutoConfiguration;

import io.grpc.InsecureChannelCredentials;
import io.grpc.TlsChannelCredentials;
import io.grpc.TlsServerCredentials;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.testing.trace.TestSpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import ch.qos.logback.classic.BasicConfigurator;
import ch.qos.logback.classic.LoggerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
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
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.logback.LogbackLoggingSystem;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;

/** AC-09, AC-10, ES-01: the three signals reach an OTLP gRPC collector through the channel of the SDK. */
class OtlpGrpcExportIT {

    private static final String PASSWORD = "changeit";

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
                    OtlpLoggingAutoConfiguration.class))
            .withPropertyValues("spring.application.name=sdk-test",
                    "management.otlp.tracing.export.enabled=true",
                    "management.otlp.metrics.export.enabled=true",
                    "management.otlp.logging.export.enabled=true");

    @Test
    void export_threeSignalsOn_reachTheCollectorOverPlaintextGrpc() throws Exception {
        try (TestCollector collector = TestCollector.plaintext()) {
            // Act: the context flushes the three signals when it closes.
            runner.withPropertyValues("OTEL_COLLECTOR_GRPC_URL=http://127.0.0.1:" + collector.port())
                    .run(context -> {
                        OpenTelemetry openTelemetry = context.getBean(OpenTelemetry.class);
                        openTelemetry.getTracer("sdk-test").spanBuilder("operation").startSpan().end();
                        openTelemetry.getLogsBridge().get("sdk-test").logRecordBuilder().setBody("hello").emit();
                        context.getBean(MeterRegistry.class).counter("sdk.test.counter").increment();
                    });

            // Assert
            assertThat(collector.traces).isNotEmpty();
            assertThat(collector.traces.getFirst().getResourceSpans(0).getScopeSpans(0).getSpans(0).getName())
                    .isEqualTo("operation");
            assertThat(collector.logs).isNotEmpty();
            assertThat(collector.logs.getFirst().getResourceLogs(0).getScopeLogs(0).getLogRecords(0).getBody()
                    .getStringValue()).isEqualTo("hello");
            assertThat(collector.metrics).isNotEmpty();
            assertThat(collector.metrics.stream()
                    .flatMap(request -> request.getResourceMetricsList().stream())
                    .flatMap(resource -> resource.getScopeMetricsList().stream())
                    .flatMap(scope -> scope.getMetricsList().stream())
                    .map(metric -> metric.getName()))
                    .contains("sdk.test.counter");
        }
    }

    @Test
    void export_collectorDown_requestPathDoesNotFail() throws IOException {
        // Arrange: a port nobody listens on.
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        // Act & Assert
        runner.withPropertyValues("OTEL_COLLECTOR_GRPC_URL=http://127.0.0.1:" + port)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    OpenTelemetry openTelemetry = context.getBean(OpenTelemetry.class);
                    assertThatCode(() -> {
                        openTelemetry.getTracer("sdk-test").spanBuilder("operation").startSpan().end();
                        openTelemetry.getLogsBridge().get("sdk-test").logRecordBuilder().setBody("x").emit();
                        context.getBean(MeterRegistry.class).counter("sdk.test.counter").increment();
                    }).doesNotThrowAnyException();
                });
    }

    // ES-01: the export failure is in the local log, which is masked like every line.
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void export_collectorDown_failureIsInTheLocalLogWithoutPersonalData(CapturedOutput output) throws IOException {
        // Arrange: the base Logback of the platform (JSON, masked) with the JUL bridge that Spring Boot installs.
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        LogbackLoggingSystem system = new LogbackLoggingSystem(getClass().getClassLoader());
        MockEnvironment environment = new MockEnvironment().withProperty("spring.application.name", "sdk-test");
        environment.setActiveProfiles("stg");
        system.beforeInitialize();
        system.initialize(new LoggingInitializationContext(environment), "classpath:logback-include-test.xml", null);
        Logger log = LoggerFactory.getLogger("com.eudistack.test");
        try {
            // Act: personal data in the log and in the MDC while the collector is down; the context flushes on close.
            runner.withPropertyValues("OTEL_COLLECTOR_GRPC_URL=http://127.0.0.1:" + port).run(context -> {
                assertThat(context).hasNotFailed();
                MDC.put("user", "x@y.es");
                log.info("login of x@y.es with otp=482913");
                MDC.clear();
                context.getBean(OpenTelemetry.class).getTracer("sdk-test").spanBuilder("operation").startSpan().end();
            });

            // Assert
            assertThat(output.getAll()).containsIgnoringCase("Failed to export").contains("login of *** with otp=***")
                    .doesNotContain("x@y.es").doesNotContain("482913");
        } finally {
            MDC.clear();
            system.cleanUp();
            LoggerContext logback = (LoggerContext) LoggerFactory.getILoggerFactory();
            logback.reset();
            new BasicConfigurator().configure(logback);
        }
    }

    @Test
    void export_httpsEndpoint_completesTheTlsHandshake(@TempDir Path directory) throws Exception {
        // Arrange
        KeyStore keyStore = selfSignedKeyStore(directory.resolve("collector.p12"));
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(keyStore, PASSWORD.toCharArray());
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keyStore);

        try (TestCollector collector = TestCollector.withCredentials(
                TlsServerCredentials.newBuilder().keyManager(keys.getKeyManagers()).build());
             OtlpGrpcChannel channel = new OtlpGrpcChannel(
                     OtlpGrpcEndpoint.parse("https://localhost:" + collector.port()),
                     TlsChannelCredentials.newBuilder().trustManager(trust.getTrustManagers()).build())) {

            // Act
            CompletableResultCode result = export(channel);

            // Assert
            assertThat(channel.tls()).isTrue();
            assertThat(result.isSuccess()).isTrue();
            assertThat(collector.traces).hasSize(1);
        }
    }

    @Test
    void export_plaintextChannelAgainstTlsCollector_fails(@TempDir Path directory) throws Exception {
        // Arrange
        KeyStore keyStore = selfSignedKeyStore(directory.resolve("collector.p12"));
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(keyStore, PASSWORD.toCharArray());

        try (TestCollector collector = TestCollector.withCredentials(
                TlsServerCredentials.newBuilder().keyManager(keys.getKeyManagers()).build());
             OtlpGrpcChannel channel = new OtlpGrpcChannel(
                     OtlpGrpcEndpoint.parse("http://localhost:" + collector.port()),
                     InsecureChannelCredentials.create())) {

            // Act
            CompletableResultCode result = export(channel);

            // Assert
            assertThat(result.isSuccess()).isFalse();
            assertThat(collector.traces).isEmpty();
        }
    }

    @SuppressWarnings("deprecation")
    private static CompletableResultCode export(OtlpGrpcChannel channel) {
        OtlpGrpcSpanExporter exporter = OtlpGrpcSpanExporter.builder()
                .setEndpoint(channel.endpoint().url())
                .setChannel(channel.channel())
                .build();
        long now = System.nanoTime();
        CompletableResultCode result = exporter.export(List.of(TestSpanData.builder()
                .setName("tls")
                .setKind(SpanKind.INTERNAL)
                .setStartEpochNanos(now)
                .setEndEpochNanos(now + 1)
                .setHasEnded(true)
                .setStatus(StatusData.unset())
                .build()));
        result.join(10, TimeUnit.SECONDS);
        exporter.shutdown().join(5, TimeUnit.SECONDS);
        return result;
    }

    /** A PKCS12 key store with a self-signed certificate for localhost, made with the keytool of the JDK. */
    private static KeyStore selfSignedKeyStore(Path file) throws Exception {
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "collector", "-keyalg", "RSA", "-keysize", "2048", "-validity", "1",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-storetype", "PKCS12",
                "-keystore", file.toString(), "-storepass", PASSWORD, "-keypass", PASSWORD)
                .redirectErrorStream(true)
                .start();
        assertThat(keytool.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(keytool.exitValue()).as(new String(keytool.getInputStream().readAllBytes())).isZero();
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(file)) {
            keyStore.load(input, PASSWORD.toCharArray());
        }
        return keyStore;
    }
}
