package com.eudistack.observability.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.eudistack.observability.MaskProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ch.qos.logback.classic.BasicConfigurator;
import ch.qos.logback.classic.LoggerContext;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.SimpleLogRecordProcessor;
import io.opentelemetry.sdk.testing.exporter.InMemoryLogRecordExporter;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.logback.LogbackLoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;

/** AC-06, AC-07, AC-08, EC-01, EC-08, ES-04: eudistack-logback-base.xml, in text, in JSON and over OTLP. */
@ExtendWith(OutputCaptureExtension.class)
class LogbackBaseConfigurationTest {

    private static final String JWT = "eyJhbGciOiJFUzI1NiJ9.eyJzdWIiOiI0MiJ9.c2lnbmF0dXJlLXZhbHVl";
    private static final String CAUSE_JWT = "eyJhbGciOiJSUzI1NiJ9.eyJhdWQiOiJ4In0.b3RoZXItc2lnbmF0dXJl";
    private static final List<String> VALUES = List.of(JWT, "abc.def-1", "dXNlcjpwYXNz", "x@y.es", "hunter2",
            "s3cr3t", "t0k3n", "482913", "7391", "12345678Z", "X1234567L", "280012345", CAUSE_JWT);
    private static final String MESSAGE = "jwt " + JWT + " Authorization: Bearer abc.def-1 Basic dXNlcjpwYXNz"
            + " mail x@y.es password=hunter2 secret=s3cr3t token=t0k3n otp=482913 pin=7391 dni 12345678Z"
            + " nie X1234567L colegiado 280012345";

    private static final Logger LOG = LoggerFactory.getLogger("com.eudistack.test");

    private final LogbackLoggingSystem system = new LogbackLoggingSystem(getClass().getClassLoader());
    private final InMemoryLogRecordExporter exported = InMemoryLogRecordExporter.create();

    @AfterEach
    void resetLogging() {
        MDC.clear();
        new MaskProperties(List.of()).apply();
        system.cleanUp();
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();
        new BasicConfigurator().configure(context);
    }

    @Test
    void textLine_localProfile_masksMessageArgumentMdcAndException(CapturedOutput output) {
        // Arrange
        initialize("local");
        MDC.put("user", "x@y.es");

        // Act
        LOG.info("{}", MESSAGE, exception());

        // Assert
        assertThat(output.getOut()).contains("[svc,,,platform]").contains("Bearer ***").contains("password=***");
        VALUES.forEach(value -> assertThat(output.getOut()).doesNotContain(value));
    }

    @Test
    void jsonLine_otherProfile_isOneMaskedObjectWithThePlatformFields(CapturedOutput output) throws Exception {
        // Arrange
        initialize("stg");
        MDC.put("tenantDomain", "a");
        MDC.put("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");
        MDC.put("spanId", "00f067aa0ba902b7");
        MDC.put("user", "x@y.es");
        MDC.put("otp", "482913");

        // Act
        LOG.error(MESSAGE, exception());

        // Assert
        String line = lastLine(output.getOut());
        JsonNode json = new ObjectMapper().readTree(line);
        assertThat(json.get("service.name").asText()).isEqualTo("svc");
        assertThat(json.get("tenantDomain").asText()).isEqualTo("a");
        assertThat(json.get("tenant").asText()).isEqualTo("a");
        assertThat(json.get("trace_id").asText()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(json.get("span_id").asText()).isEqualTo("00f067aa0ba902b7");
        assertThat(json.has("tenant.id")).isFalse();
        assertThat(json.get("otp").asText()).isEqualTo("***");
        assertThat(json.get("message").asText()).contains("Bearer ***").contains("password=***");
        assertThat(json.get("stack_trace").asText()).contains("IllegalStateException");
        VALUES.forEach(value -> assertThat(line).doesNotContain(value));
    }

    @Test
    void jsonLine_noTenantNorTrace_writesPlatformAndEmptyIds(CapturedOutput output) throws Exception {
        // Arrange
        initialize("stg");

        // Act
        LOG.warn("no tenant");

        // Assert
        JsonNode json = new ObjectMapper().readTree(lastLine(output.getOut()));
        assertThat(json.get("tenantDomain").asText()).isEqualTo("platform");
        assertThat(json.get("tenant").asText()).isEqualTo("platform");
        assertThat(json.get("trace_id").asText()).isEmpty();
        assertThat(json.get("span_id").asText()).isEmpty();
    }

    @Test
    void jsonLine_extraPattern_isMaskedWithTheBase(CapturedOutput output) {
        // Arrange
        initialize("stg");
        new MaskProperties(List.of("EXP-[0-9]{6}")).apply();

        // Act
        LOG.info("expediente EXP-123456 y correo x@y.es");

        // Assert
        assertThat(lastLine(output.getOut())).doesNotContain("EXP-123456").doesNotContain("x@y.es");
    }

    @Test
    void otlpRecord_installed_isMaskedWithTheExceptionAsAttributes() {
        // Arrange
        initialize("stg");
        install();
        MDC.put("user", "x@y.es");
        MDC.put("otp", "482913");

        // Act
        LOG.error("{}", MESSAGE, exception());

        // Assert
        LogRecordData record = exported.getFinishedLogRecordItems().getLast();
        String body = record.getBodyValue().asString();
        Attributes attributes = record.getAttributes();
        assertThat(body).contains("Bearer ***");
        assertThat(attributes.get(AttributeKey.stringKey("otp"))).isEqualTo("***");
        assertThat(attributes.get(AttributeKey.stringKey("exception.type"))).isEqualTo("java.lang.IllegalStateException");
        assertThat(attributes.get(AttributeKey.stringKey("exception.stacktrace")))
                .contains("Caused by").contains("Suppressed");
        String everything = body + attributes;
        VALUES.forEach(value -> assertThat(everything).doesNotContain(value));
    }

    @Test
    void otlpRecord_belowInfo_isNotExported() {
        // Arrange
        initialize("stg");
        install();

        // Act
        LOG.debug("debug line");

        // Assert
        assertThat(exported.getFinishedLogRecordItems()).isEmpty();
    }

    @Test
    void otlpRecord_loggedBeforeInstall_isBufferedMaskedAndExportedOnInstall() {
        // Arrange
        initialize("stg");

        // Act
        LOG.info("early otp=482913 for x@y.es");
        install();

        // Assert
        assertThat(exported.getFinishedLogRecordItems()).singleElement()
                .satisfies(record -> assertThat(record.getBodyValue().asString())
                        .isEqualTo("early otp=*** for ***"));
    }

    @Test
    void installer_exportOff_detachesTheOtlpAppender() {
        // Arrange
        initialize("stg");
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();

        // Act
        new OpenTelemetryAppenderInstaller(sdk(), false).afterPropertiesSet();

        // Assert
        assertThat(context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("EUDISTACK_OTLP")).isNull();
        assertThat(context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("EUDISTACK_CONSOLE")).isNotNull();
    }

    @Test
    void installer_exportOn_connectsTheAppender() {
        // Arrange
        initialize("stg");

        // Act
        new OpenTelemetryAppenderInstaller(sdk(), true).afterPropertiesSet();
        LOG.info("connected");

        // Assert
        assertThat(exported.getFinishedLogRecordItems()).extracting(r -> r.getBodyValue().asString())
                .contains("connected");
    }

    private void initialize(String profile) {
        MockEnvironment environment = new MockEnvironment().withProperty("spring.application.name", "svc");
        environment.setActiveProfiles(profile);
        system.beforeInitialize();
        system.initialize(new LoggingInitializationContext(environment), "classpath:logback-include-test.xml", null);
    }

    private void install() {
        OpenTelemetryAppender.install(sdk());
    }

    private OpenTelemetrySdk sdk() {
        return OpenTelemetrySdk.builder()
                .setLoggerProvider(SdkLoggerProvider.builder()
                        .addLogRecordProcessor(SimpleLogRecordProcessor.create(exported))
                        .build())
                .build();
    }

    private static Exception exception() {
        IllegalStateException failure = new IllegalStateException("failed for x@y.es",
                new IllegalArgumentException("bad token " + CAUSE_JWT));
        failure.addSuppressed(new RuntimeException("suppressed otp=482913"));
        return failure;
    }

    private static String lastLine(String out) {
        String[] lines = out.strip().split("\\R");
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].startsWith("{")) {
                return lines[i];
            }
        }
        throw new AssertionError("No JSON line in " + Map.of("out", out));
    }
}
