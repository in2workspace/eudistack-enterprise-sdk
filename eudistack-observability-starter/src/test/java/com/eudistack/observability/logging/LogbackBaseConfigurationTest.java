package com.eudistack.observability.logging;

import static net.logstash.logback.argument.StructuredArguments.kv;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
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

    // EC-08: the e-mail encoded with %40 and the JSON with "password":"<value>" inside a message.
    private static final String EC08_MESSAGE = "Authorization: Bearer tkn-9f8e7d Basic Y3JlZDEyMw== mail"
            + " juan.perez%40example.es body {\"password\":\"pw-Zq81\",\"user\":\"ana\"}";
    private static final List<String> EC08_VALUES = List.of("tkn-9f8e7d", "Y3JlZDEyMw==", "juan.perez", "example.es",
            "pw-Zq81", JWT, CAUSE_JWT, "482913");

    // OID4VCI and OAuth: an SD-JWT with its disclosures, the pre-authorized code and the PKCE verifier.
    private static final String SD_JWT = JWT + "~WyJfMjZiYzRMVC1hYzZxMktJNmNCVzVlcyIsImZhbWlseV9uYW1lIiwiTcO2Yml1cyJd~";
    private static final String OID4VCI_MESSAGE = "credential " + SD_JWT + " token request"
            + " pre-authorized_code=SplxlOBeZQQYbYS6 code_verifier=dBjftJeZ4CVPmB92K27uhb c_nonce: tZignsnFbpM8";
    private static final List<String> OID4VCI_VALUES = List.of("SplxlOBeZQQYbYS6", "dBjftJeZ4CVPmB92K27uhb",
            "tZignsnFbpM8", "WyJfMjZiYzRMVC1hYzZxMktJNmNCVzVlcyIsImZhbWlseV9uYW1lIiwiTcO2Yml1cyJd", "eyJ");

    // The default limit of the OpenTelemetry appender (numLogsCapturedBeforeOtelInstall).
    private static final int BUFFER_LIMIT = 1000;

    private static final List<String> NUMBERS = List.of("482913", "7391", "280012345", "99887766");

    // W2 of the review: a list, a map, a byte[] and a boolean under a secret key.
    private static final byte[] SECRET_BYTES = "s3cr3tD".getBytes(StandardCharsets.UTF_8);
    private static final List<String> STRUCTURED = List.of("s3cr3tA", "s3cr3tB", "s3cr3tC", "s3cr3tD",
            Base64.getEncoder().encodeToString(SECRET_BYTES));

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
    void textLine_numericArguments_areMaskedByKey(CapturedOutput output) {
        // Arrange
        initialize("local");

        // Act
        logNumbers();

        // Assert
        NUMBERS.forEach(value -> assertThat(output.getOut()).doesNotContain(value));
    }

    @Test
    void jsonLine_numericArguments_areMaskedByKeyAsOverOtlp(CapturedOutput output) throws Exception {
        // Arrange
        initialize("stg");

        // Act
        logNumbers();

        // Assert
        String line = lastLine(output.getOut());
        JsonNode json = new ObjectMapper().readTree(line);
        assertThat(json.get("otp").asText()).isEqualTo("***");
        assertThat(json.get("pin").asText()).isEqualTo("***");
        assertThat(json.get("password").asText()).isEqualTo("***");
        assertThat(json.get("colegiado").asText()).isEqualTo("***");
        assertThat(json.get("attempts").isNumber()).isTrue();
        assertThat(json.get("attempts").asInt()).isEqualTo(3);
        NUMBERS.forEach(value -> assertThat(line).doesNotContain(value));
    }

    @Test
    void jsonLine_timestamp_isNotMasked(CapturedOutput output) throws Exception {
        // Arrange
        initialize("stg");

        // Act
        LOG.info("time");

        // Assert
        JsonNode json = new ObjectMapper().readTree(lastLine(output.getOut()));
        assertThat(json.get("@timestamp").asText()).doesNotContain("***");
    }

    @Test
    void otlpRecord_numericArguments_areMaskedByKey() {
        // Arrange
        initialize("stg");
        install();

        // Act
        logNumbers();

        // Assert
        LogRecordData record = exported.getFinishedLogRecordItems().getLast();
        String everything = record.getBodyValue().asString() + record.getAttributes();
        NUMBERS.forEach(value -> assertThat(everything).doesNotContain(value));
    }

    // AC-06, NFR-3: a secret key masks the whole value, whatever its type, in the three outputs.
    @Test
    void textLine_structuredValuesUnderASecretKey_areMaskedWhole(CapturedOutput output) {
        // Arrange
        initialize("local");

        // Act
        logStructured();

        // Assert
        STRUCTURED.forEach(value -> assertThat(output.getOut()).doesNotContain(value));
    }

    @Test
    void jsonLine_structuredValuesUnderASecretKey_areMaskedWhole(CapturedOutput output) throws Exception {
        // Arrange
        initialize("stg");

        // Act
        logStructured();

        // Assert
        String line = lastLine(output.getOut());
        JsonNode json = new ObjectMapper().readTree(line);
        assertThat(json.get("password").asText()).isEqualTo("***");
        assertThat(json.get("client_secret").asText()).isEqualTo("***");
        assertThat(json.get("secret").asText()).isEqualTo("***");
        assertThat(json.get("api_key").asText()).isEqualTo("***");
        assertThat(json.get("names").isArray()).isTrue();
        STRUCTURED.forEach(value -> assertThat(line).doesNotContain(value));
    }

    @Test
    void otlpRecord_structuredValuesUnderASecretKey_areMaskedWhole() {
        // Arrange
        initialize("stg");
        install();

        // Act
        logStructured();

        // Assert
        LogRecordData record = exported.getFinishedLogRecordItems().getLast();
        String everything = record.getBodyValue().asString() + record.getAttributes();
        STRUCTURED.forEach(value -> assertThat(everything).doesNotContain(value));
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
        // An unquoted secret takes the rest of the line up to the next key (review EUD-379 W1).
        LOG.info("early otp=482913 for x@y.es");
        install();

        // Assert
        assertThat(exported.getFinishedLogRecordItems()).singleElement()
                .satisfies(record -> assertThat(record.getBodyValue().asString())
                        .isEqualTo("early otp=***"));
    }

    // EC-08
    @Test
    void textLine_bearerBasicPercentEncodedMailAndJsonPassword_keepsTheWordsAndMasksTheValues(CapturedOutput output) {
        // Arrange
        initialize("local");

        // Act
        LOG.error(EC08_MESSAGE, exception());

        // Assert
        assertThat(output.getOut()).contains("Bearer ***").contains("Basic ***")
                .contains("\"password\":\"***\"").contains("\"user\":\"ana\"")
                .contains("Caused by").contains("Suppressed");
        EC08_VALUES.forEach(value -> assertThat(output.getOut()).doesNotContain(value));
    }

    // EC-08
    @Test
    void jsonLine_bearerBasicPercentEncodedMailAndJsonPassword_keepsTheWordsAndMasksTheValues(CapturedOutput output)
            throws Exception {
        // Arrange
        initialize("stg");

        // Act
        LOG.error(EC08_MESSAGE, exception());

        // Assert
        String line = lastLine(output.getOut());
        JsonNode json = new ObjectMapper().readTree(line);
        assertThat(json.get("message").asText()).contains("Bearer ***").contains("Basic ***")
                .contains("\"password\":\"***\"").contains("\"user\":\"ana\"");
        assertThat(json.get("stack_trace").asText()).contains("Caused by").contains("Suppressed");
        EC08_VALUES.forEach(value -> assertThat(line).doesNotContain(value));
    }

    // EC-08
    @Test
    void otlpRecord_bearerBasicPercentEncodedMailAndJsonPassword_keepsTheWordsAndMasksTheValues() {
        // Arrange
        initialize("stg");
        install();

        // Act
        LOG.error(EC08_MESSAGE, exception());

        // Assert
        LogRecordData record = exported.getFinishedLogRecordItems().getLast();
        String body = record.getBodyValue().asString();
        assertThat(body).contains("Bearer ***").contains("Basic ***").contains("\"password\":\"***\"")
                .contains("\"user\":\"ana\"");
        assertThat(record.getAttributes().get(AttributeKey.stringKey("exception.stacktrace")))
                .contains("Caused by").contains("Suppressed");
        String everything = body + record.getAttributes();
        EC08_VALUES.forEach(value -> assertThat(everything).doesNotContain(value));
    }

    @Test
    void textLine_oid4vciSecretsAndSdJwt_areMasked(CapturedOutput output) {
        // Arrange
        initialize("local");

        // Act
        LOG.info(OID4VCI_MESSAGE);

        // Assert
        assertThat(output.getOut()).contains("pre-authorized_code=***").contains("code_verifier=***")
                .contains("c_nonce: ***").contains("credential ***");
        OID4VCI_VALUES.forEach(value -> assertThat(output.getOut()).doesNotContain(value));
    }

    @Test
    void jsonLine_oid4vciSecretsAndSdJwt_areMaskedInTheMessageAndByKey(CapturedOutput output) throws Exception {
        // Arrange
        initialize("stg");

        // Act
        LOG.atInfo().addKeyValue("pre-authorized_code", "SplxlOBeZQQYbYS6")
                .addKeyValue("code_verifier", "dBjftJeZ4CVPmB92K27uhb").log(OID4VCI_MESSAGE);

        // Assert
        String line = lastLine(output.getOut());
        JsonNode json = new ObjectMapper().readTree(line);
        assertThat(json.get("pre-authorized_code").asText()).isEqualTo("***");
        assertThat(json.get("code_verifier").asText()).isEqualTo("***");
        assertThat(json.get("message").asText()).contains("pre-authorized_code=***").contains("credential ***");
        OID4VCI_VALUES.forEach(value -> assertThat(line).doesNotContain(value));
    }

    @Test
    void otlpRecord_oid4vciSecretsAndSdJwt_areMaskedInTheBodyAndByKey() {
        // Arrange
        initialize("stg");
        install();

        // Act
        LOG.atInfo().addKeyValue("pre-authorized_code", "SplxlOBeZQQYbYS6")
                .addKeyValue("code_verifier", "dBjftJeZ4CVPmB92K27uhb").log(OID4VCI_MESSAGE);

        // Assert
        LogRecordData record = exported.getFinishedLogRecordItems().getLast();
        assertThat(record.getBodyValue().asString()).contains("pre-authorized_code=***").contains("credential ***");
        String everything = record.getBodyValue().asString() + record.getAttributes();
        OID4VCI_VALUES.forEach(value -> assertThat(everything).doesNotContain(value));
    }

    // ES-04
    @Test
    void otlpRecord_loggedBeforeInstallAboveTheBuffer_areDiscardedWithoutErrorAndTheKeptOnesAreMasked() {
        // Arrange
        initialize("stg");

        // Act
        for (int i = 0; i < BUFFER_LIMIT + 50; i++) {
            LOG.info("early {} otp=482913 for x@y.es", i);
        }
        install();

        // Assert: the first ones are kept, in order and masked; the rest above the limit is discarded.
        List<LogRecordData> records = exported.getFinishedLogRecordItems();
        assertThat(records).hasSize(BUFFER_LIMIT);
        assertThat(records.getFirst().getBodyValue().asString()).isEqualTo("early 0 otp=***");
        assertThat(records.getLast().getBodyValue().asString()).isEqualTo("early " + (BUFFER_LIMIT - 1) + " otp=***");
        records.forEach(record -> assertThat(record.getBodyValue().asString())
                .doesNotContain("482913").doesNotContain("x@y.es"));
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

    private static void logNumbers() {
        LOG.atInfo().addKeyValue("password", 99887766).addKeyValue("attempts", 3)
                .log("codes {} {} {}", kv("otp", 482913), kv("pin", 7391), kv("colegiado", 280012345L));
    }

    private static void logStructured() {
        LOG.atInfo().addKeyValue("password", List.of("s3cr3tA", "s3cr3tB"))
                .addKeyValue("client_secret", Map.of("value", "s3cr3tC"))
                .log("values {} {} {}", kv("secret", SECRET_BYTES), kv("api_key", true), kv("names", List.of("ana")));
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
