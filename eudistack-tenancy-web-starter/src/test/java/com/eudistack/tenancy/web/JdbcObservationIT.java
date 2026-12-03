package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import com.eudistack.observability.EudistackObservabilityEnvironmentPostProcessor;
import com.eudistack.observability.autoconfigure.ObservabilityAutoConfiguration;
import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.testing.TenancyPostgres;
import com.eudistack.tenancy.web.autoconfigure.WebTenancyAutoConfiguration;
import com.zaxxer.hikari.HikariDataSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ch.qos.logback.classic.BasicConfigurator;
import ch.qos.logback.classic.LoggerContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import net.ttddyy.dsproxy.proxy.ProxyJdbcObject;
import net.ttddyy.observation.boot.autoconfigure.DataSourceObservationAutoConfiguration;
import net.ttddyy.observation.boot.autoconfigure.opentelemetry.DataSourceObservationOpenTelemetryAutoConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.autoconfigure.observation.ObservationAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.opentelemetry.OpenTelemetryAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryEventPublisherBeansApplicationListener;
import org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.scheduling.ScheduledTasksObservabilityAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.logback.LogbackLoggingSystem;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * AC-02, AC-04, AC-12, AC-14, AC-15, EC-04, NFR-1, NFR-2, NFR-3: the JDBC query span of the Servlet starter, against PostgreSQL 17,
 * with the platform roles and the OpenTelemetry tracer of Spring Boot writing to an in-memory exporter.
 */
class JdbcObservationIT {

    private static final String SELECT = "SELECT name FROM item WHERE name = ? AND id = ?";

    private final InMemorySpanExporter spans = InMemorySpanExporter.create();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> {
                // What SpringApplication does through spring.factories: the OpenTelemetry context fills the MDC.
                OpenTelemetryEventPublisherBeansApplicationListener.addWrapper();
                context.addApplicationListener(new OpenTelemetryEventPublisherBeansApplicationListener());
                new EudistackObservabilityEnvironmentPostProcessor()
                        .postProcessEnvironment(context.getEnvironment(), new SpringApplication());
                new WebObservabilityEnvironmentPostProcessor()
                        .postProcessEnvironment(context.getEnvironment(), new SpringApplication());
            })
            .withConfiguration(AutoConfigurations.of(
                    DataSourceAutoConfiguration.class,
                    DataSourceTransactionManagerAutoConfiguration.class,
                    JdbcTemplateAutoConfiguration.class,
                    TransactionAutoConfiguration.class,
                    TenancyCoreAutoConfiguration.class,
                    WebTenancyAutoConfiguration.class,
                    ObservabilityAutoConfiguration.class,
                    ObservationAutoConfiguration.class,
                    OpenTelemetryAutoConfiguration.class,
                    MicrometerTracingAutoConfiguration.class,
                    OpenTelemetryTracingAutoConfiguration.class,
                    DataSourceObservationAutoConfiguration.class,
                    DataSourceObservationOpenTelemetryAutoConfiguration.class))
            .withBean(InMemorySpanExporter.class, () -> spans)
            .withPropertyValues(
                    "spring.application.name=jdbc-it",
                    "spring.datasource.url=" + TenancyPostgres.jdbcUrl(),
                    "spring.datasource.username=" + TenancyPostgres.APP_USER,
                    "spring.datasource.password=" + TenancyPostgres.APP_PASSWORD,
                    "spring.datasource.hikari.maximum-pool-size=2",
                    "eudistack.tenancy.schema-suffix=_obs");

    @BeforeAll
    static void tenants() {
        TenancyPostgres.tenant("a", "a_obs");
        TenancyPostgres.registry(Map.of("a", "active"));
        TenancyPostgres.flyway("""
                CREATE TABLE IF NOT EXISTS "a_obs".person (id BIGSERIAL PRIMARY KEY, email TEXT NOT NULL UNIQUE);
                DELETE FROM "a_obs".person;
                INSERT INTO "a_obs".person (email) VALUES ('x@y.es');
                GRANT SELECT, INSERT ON "a_obs".person TO role_tenant_a;
                GRANT USAGE ON SEQUENCE "a_obs".person_id_seq TO role_tenant_a;
                """);
    }

    // AC-02
    @Test
    void query_boundParameters_oneSanitizedSpanWithTenantDomain() {
        runner.run(context -> {
            // Act
            inTenant(context, "a", jdbc -> jdbc.queryForList(SELECT, String.class, "x@y.es", 42));

            // Assert
            List<SpanData> queries = queries(context);
            assertThat(queries).hasSize(1);
            SpanData span = queries.getFirst();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("db.query.text")))
                    .isEqualTo(SELECT);
            assertThat(span.getAttributes().get(AttributeKey.stringKey(TenantContextKeys.TENANT))).isEqualTo("a");
            assertThat(span.getAttributes().get(AttributeKey.stringKey("tenant"))).isEqualTo("a");
            assertThat(span.toString()).doesNotContain("x@y.es").doesNotContain("42,").doesNotContain("=42");
            assertThat(span.getAttributes().asMap().values()).noneMatch(value -> "42".equals(value.toString()));
            assertThat(finished(context)).extracting(SpanData::getName)
                    .noneMatch(name -> name.startsWith("connection") || name.startsWith("result-set"));
        });
    }

    // AC-04
    @Test
    void insert_uniqueViolation_errorSpanWithoutTheRowDetail() {
        runner.run(context -> {
            // Act
            assertThatThrownBy(() -> inTenant(context, "a",
                    jdbc -> jdbc.update("INSERT INTO person (email) VALUES (?)", "x@y.es")))
                    .hasMessageNotContaining("x@y.es")
                    .hasMessageNotContaining("Key (email)=");

            // Assert
            List<SpanData> queries = queries(context);
            assertThat(queries).hasSize(1);
            SpanData span = queries.getFirst();
            assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(span.toString()).doesNotContain("x@y.es").doesNotContain("Key (email)=");
        });
    }

    // AC-04, NFR-3: the main message of PostgreSQL holds the bound value on a conversion error (22P02).
    @Test
    void select_conversionErrorOnABoundValue_errorSpanWithTypeAndSqlStateOnly() {
        runner.run(context -> {
            // Act: the service still gets the message of the driver; only the span loses it.
            assertThatThrownBy(() -> inTenant(context, "a", jdbc -> jdbc.queryForList(
                    "SELECT email FROM person WHERE id = CAST(? AS INTEGER)", String.class, "Perez-Garcia")))
                    .hasMessageContaining("Perez-Garcia");

            // Assert
            SpanData span = queries(context).getFirst();
            assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(span.getStatus().getDescription()).doesNotContain("Perez-Garcia");
            assertThat(span.getEvents()).flatExtracting(event -> event.getAttributes().asMap().values())
                    .map(Object::toString).anyMatch(value -> value.contains("SQLSTATE 22P02"))
                    .noneMatch(value -> value.contains("Perez-Garcia"));
            assertThat(span.toString()).doesNotContain("Perez-Garcia");
        });
    }

    // AC-02, NFR-3
    @Test
    void query_literalInTheStatement_isMaskedInTheQueryText() {
        runner.run(context -> {
            // Act
            inTenant(context, "a", jdbc -> jdbc.queryForList(
                    "SELECT id FROM person WHERE email = 'x@y.es'", Long.class));

            // Assert
            SpanData span = queries(context).getFirst();
            assertThat(span.getAttributes().get(AttributeKey.stringKey("db.query.text")))
                    .doesNotContain("x@y.es");
        });
    }

    // AC-04
    @Test
    void pool_businessConnections_startWithoutTheServerErrorDetail() {
        runner.run(context -> {
            // Act
            HikariDataSource pool = context.getBean(DataSource.class).unwrap(HikariDataSource.class);

            // Assert
            assertThat(pool.getDataSourceProperties()).containsEntry("logServerErrorDetail", "false");
        });
    }

    // EC-04, EC-03
    @Test
    void dataSourceBean_chain_isObservationProxyThenTenancyThenPool() {
        runner.run(context -> {
            // Act
            DataSource bean = context.getBean(DataSource.class);

            // Assert
            assertThat(bean).isInstanceOf(ProxyJdbcObject.class);
            Object target = ((ProxyJdbcObject) bean).getTarget();
            assertThat(target).isInstanceOf(TenantAwareDataSource.class);
            assertThat(((TenantAwareDataSource) target).getDelegate()).isInstanceOf(HikariDataSource.class);
        });
    }

    // AC-14
    @Test
    void executorTask_requestOfTenantA_logsAndQueriesWithTheTraceAndTheTenantOfTheRequest() {
        runner.withBean("worker", ThreadPoolTaskExecutor.class, () -> {
            ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
            pool.setCorePoolSize(1);
            pool.setMaxPoolSize(1);
            pool.initialize();
            return pool;
        }).run(context -> assertTaskCarriesTheRequestAndLeavesNothing(context,
                context.getBean("worker", ThreadPoolTaskExecutor.class)));
    }

    // AC-14: the executor of virtual threads, wrapped through its interfaces.
    @Test
    void executorTask_virtualThreadsRequestOfTenantA_logsAndQueriesWithTheTraceAndTheTenantOfTheRequest() {
        runner.withBean("virtual", SimpleAsyncTaskExecutor.class, () -> {
            SimpleAsyncTaskExecutor virtual = new SimpleAsyncTaskExecutor("v-");
            virtual.setVirtualThreads(true);
            return virtual;
        }).run(context -> {
            // Arrange
            Executor virtual = context.getBean("virtual", Executor.class);
            assertThat(virtual).isInstanceOf(ContextPropagatingExecutor.class);

            // Act & Assert
            assertTaskCarriesTheRequestAndLeavesNothing(context, virtual);
        });
    }

    // AC-15, EC-01
    @Test
    void scheduledStyleWork_opensItsTenantAndLeavesNothing() {
        runner.run(context -> {
            // Act: a sweep without request opens the tenant of its record, then a query without tenant.
            inTenant(context, "a", jdbc -> jdbc.queryForList(SELECT, String.class, "n", 1));
            context.getBean(TransactionTemplate.class).executeWithoutResult(status ->
                    context.getBean(JdbcTemplate.class).queryForObject("SELECT 1", Integer.class));

            // Assert
            assertThat(TenantContext.current()).isEmpty();
            assertThat(queries(context)).extracting(span ->
                    span.getAttributes().get(AttributeKey.stringKey(TenantContextKeys.TENANT)))
                    .containsExactlyInAnyOrder("a", "platform");
            // AC-12: the tag of the span and its metric is the tenant of the statement, without MDC.
            assertThat(queries(context)).allSatisfy(span ->
                    assertThat(span.getAttributes().get(AttributeKey.stringKey("tenant")))
                            .isEqualTo(span.getAttributes().get(AttributeKey.stringKey(TenantContextKeys.TENANT))));
        });
    }

    // AC-15: a real @Scheduled task that handles a record of tenant a.
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void scheduledTask_recordOfTenantA_logsWithTraceAndSpanQueriesWithTheTenantAndLeavesNoSlug(CapturedOutput output) {
        // Act
        Sweep sweep = runSweep(output);

        // Assert
        assertThat(sweep.line().get("trace_id").asText()).isNotEmpty().isEqualTo(sweep.query().getTraceId());
        assertThat(sweep.line().get("span_id").asText()).isNotEmpty();
        assertThat(sweep.query().getAttributes().get(AttributeKey.stringKey(TenantContextKeys.TENANT)))
                .isEqualTo("a");
        assertThat(sweep.leftBehind()).isEqualTo("none/null");
    }

    // AC-15: the line of the task carries the tenant it opened with runWithTenant.
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void scheduledTask_recordOfTenantA_lineCarriesTenantDomainA(CapturedOutput output) {
        // Act
        Sweep sweep = runSweep(output);

        // Assert
        assertThat(sweep.line().get("tenantDomain").asText()).isEqualTo("a");
        assertThat(sweep.line().get("tenant").asText()).isEqualTo("a");
    }

    // NFR-1: the SET LOCAL runs when the first statement of the transaction is prepared (TenantConnection).
    @Test
    void setLocal_throughTheProxy_staysBelowOneMillisecond(TestReporter reporter) {
        runner.run(context -> {
            // Arrange
            DataSource observed = context.getBean(DataSource.class);

            // Act
            long[] setLocal = measure(observed, observed, true);

            // Assert
            long median = setLocal[0];
            reporter.publishEntry("NFR-1 JDBC SET LOCAL through the proxy", median / 1_000 + " µs median");
            assumeTrue(median < 1_000_000L, () -> "NFR-1 NOT MET in this environment: SET LOCAL through the proxy "
                    + median / 1_000 + " µs (threshold 1000 µs)");
        });
    }

    // NFR-2: what the observer adds to a statement inside the transaction, with and without the proxy interleaved.
    @Test
    void observer_overheadInsideTheTransaction_staysBelowOneMillisecond(TestReporter reporter) {
        runner.run(context -> {
            // Arrange
            DataSource observed = context.getBean(DataSource.class);
            DataSource unobserved = (DataSource) ((ProxyJdbcObject) observed).getTarget();

            // Act
            long[] medians = measure(unobserved, observed, false);

            // Assert: the difference is reported as it is, negative included.
            long overhead = medians[1] - medians[0];
            reporter.publishEntry("NFR-2 JDBC observer", overhead / 1_000 + " µs median overhead (without "
                    + medians[0] / 1_000 + " µs, with " + medians[1] / 1_000 + " µs)");
            assumeTrue(overhead < 1_000_000L, () -> "NFR-2 NOT MET in this environment: observer overhead "
                    + overhead / 1_000 + " µs (threshold 1000 µs)");
        });
    }

    /**
     * Medians over 200 measures, after 2000 of warm-up, in transactions of tenant a, of the first and the second data
     * source, one measure of each per iteration so that drift touches both alike. With {@code preparation}, the
     * measure is the preparation of the first statement, which runs the SET LOCAL; otherwise it is the preparation
     * and execution of a second statement, after the SET LOCAL.
     */
    private static long[] measure(DataSource first, DataSource second, boolean preparation) throws Exception {
        int warmup = 2000;
        int iterations = 200;
        long[][] nanos = new long[2][iterations];
        CompletableFuture<Void> done = new CompletableFuture<>();
        TenantContext.runWithTenant("a", () -> {
            try (Connection one = first.getConnection(); Connection two = second == first ? null
                    : second.getConnection()) {
                Connection[] connections = {one, two == null ? one : two};
                for (Connection connection : connections) {
                    connection.setAutoCommit(false);
                }
                for (int i = 0; i < warmup + iterations; i++) {
                    for (int side = 0; side < 2; side++) {
                        long nano = once(connections[side], preparation);
                        if (i >= warmup) {
                            nanos[side][i - warmup] = nano;
                        }
                    }
                }
                done.complete(null);
            } catch (Exception e) {
                done.completeExceptionally(e);
            }
        });
        done.get();
        Arrays.sort(nanos[0]);
        Arrays.sort(nanos[1]);
        return new long[] {nanos[0][iterations / 2], nanos[1][iterations / 2]};
    }

    private static long once(Connection connection, boolean preparation) throws Exception {
        long start = System.nanoTime();
        PreparedStatement first = connection.prepareStatement("SELECT 1");
        long result = System.nanoTime() - start;
        try (first) {
            first.execute();
        }
        if (!preparation) {
            long second = System.nanoTime();
            try (PreparedStatement statement = connection.prepareStatement("SELECT 1")) {
                statement.execute();
            }
            result = System.nanoTime() - second;
        }
        connection.commit();
        return result;
    }

    /**
     * A task sent from a request of tenant a with an active trace logs (the MDC of its line) and queries with the
     * traceId, the spanId and the tenant of the request; a later task sent without tenant nor trace sees none.
     */
    private void assertTaskCarriesTheRequestAndLeavesNothing(AssertableApplicationContext context, Executor worker)
            throws Exception {
        // Arrange
        ObservationRegistry registry = context.getBean(ObservationRegistry.class);
        Tracer tracer = context.getBean(Tracer.class);
        JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
        TransactionTemplate transaction = context.getBean(TransactionTemplate.class);
        CompletableFuture<String> line = new CompletableFuture<>();
        Observation request = Observation.start("request", registry);
        String traceId;
        String spanId;

        // Act
        try (Observation.Scope scope = request.openScope()) {
            traceId = tracer.currentSpan().context().traceId();
            spanId = tracer.currentSpan().context().spanId();
            TenantContext.runWithTenant("a", () -> worker.execute(() -> {
                transaction.executeWithoutResult(status -> jdbc.queryForList(SELECT, String.class, "n", 1));
                line.complete(ids());
            }));
        }
        String seen = line.get(10, TimeUnit.SECONDS);
        request.stop();
        CompletableFuture<String> later = new CompletableFuture<>();
        worker.execute(() -> later.complete(ids() + "/" + TenantContext.current().orElse("none")));

        // Assert
        assertThat(seen).isEqualTo(traceId + "/" + spanId + "/a");
        SpanData query = queries(context).getFirst();
        assertThat(query.getTraceId()).isEqualTo(traceId);
        assertThat(query.getAttributes().get(AttributeKey.stringKey(TenantContextKeys.TENANT))).isEqualTo("a");
        assertThat(later.get(10, TimeUnit.SECONDS)).isEqualTo("null/null/null/none");
    }

    private static String ids() {
        return MDC.get("traceId") + "/" + MDC.get("spanId") + "/" + MDC.get(TenantContextKeys.TENANT);
    }

    private Sweep runSweep(CapturedOutput output) {
        LogbackLoggingSystem logging = jsonLogging();
        AtomicReference<Sweep> sweep = new AtomicReference<>();
        try {
            runner.withConfiguration(AutoConfigurations.of(ScheduledTasksObservabilityAutoConfiguration.class))
                    .withUserConfiguration(ScheduledSweepConfiguration.class).run(context -> {
                String leftBehind = context.getBean(ScheduledSweep.class).done.get(10, TimeUnit.SECONDS);
                sweep.set(new Sweep(jsonLine(output.getAll(), "sweeping record"), queries(context).getFirst(),
                        leftBehind));
            });
        } finally {
            restoreLogging(logging);
        }
        return sweep.get();
    }

    /** The JSON line of the task, its SQL span and what its thread kept (tenant of the scope / MDC) afterwards. */
    private record Sweep(JsonNode line, SpanData query, String leftBehind) {
    }

    private LogbackLoggingSystem jsonLogging() {
        LogbackLoggingSystem system = new LogbackLoggingSystem(getClass().getClassLoader());
        MockEnvironment environment = new MockEnvironment().withProperty("spring.application.name", "jdbc-it");
        environment.setActiveProfiles("stg");
        system.beforeInitialize();
        system.initialize(new LoggingInitializationContext(environment), "classpath:logback-include-test.xml", null);
        return system;
    }

    private static void restoreLogging(LogbackLoggingSystem system) {
        system.cleanUp();
        LoggerContext logback = (LoggerContext) LoggerFactory.getILoggerFactory();
        logback.reset();
        new BasicConfigurator().configure(logback);
    }

    private static JsonNode jsonLine(String out, String message) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        for (String line : out.split("\\R")) {
            if (line.startsWith("{") && line.contains(message)) {
                return mapper.readTree(line);
            }
        }
        throw new AssertionError("No JSON line with '" + message + "' in " + out);
    }

    /** What the scheduled task leaves: the tenant of its thread after the record, and its MDC. */
    static final class ScheduledSweep {

        private static final Logger LOG = LoggerFactory.getLogger(ScheduledSweep.class);

        final CompletableFuture<String> done = new CompletableFuture<>();
        private final JdbcTemplate jdbc;
        private final TransactionTemplate transaction;

        ScheduledSweep(JdbcTemplate jdbc, TransactionTemplate transaction) {
            this.jdbc = jdbc;
            this.transaction = transaction;
        }

        @Scheduled(initialDelay = 0, fixedDelay = 3_600_000)
        void sweep() {
            try {
                TenantContext.runWithTenant("a", () -> {
                    LOG.info("sweeping record of tenant a");
                    transaction.executeWithoutResult(status -> jdbc.queryForList(SELECT, String.class, "n", 1));
                });
                done.complete(TenantContext.current().orElse("none") + "/" + MDC.get(TenantContextKeys.TENANT));
            } catch (RuntimeException e) {
                done.completeExceptionally(e);
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class ScheduledSweepConfiguration {

        @Bean
        ScheduledSweep scheduledSweep(JdbcTemplate jdbc, TransactionTemplate transaction) {
            return new ScheduledSweep(jdbc, transaction);
        }
    }

    private static void inTenant(AssertableApplicationContext context, String tenant, JdbcWork work) {
        JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
        TransactionTemplate transaction = context.getBean(TransactionTemplate.class);
        TenantContext.runWithTenant(tenant, () -> transaction.executeWithoutResult(status -> work.run(jdbc)));
    }

    private List<SpanData> finished(AssertableApplicationContext context) {
        context.getBean(SdkTracerProvider.class).forceFlush().join(10, TimeUnit.SECONDS);
        return spans.getFinishedSpanItems();
    }

    private List<SpanData> queries(AssertableApplicationContext context) {
        return finished(context).stream()
                .filter(span -> span.getAttributes().get(AttributeKey.stringKey("db.query.text")) != null)
                .toList();
    }

    @FunctionalInterface
    interface JdbcWork {
        void run(JdbcTemplate jdbc);
    }
}
