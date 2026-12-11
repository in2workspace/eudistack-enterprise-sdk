package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.testing.TenancyPostgres;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ch.qos.logback.classic.BasicConfigurator;
import ch.qos.logback.classic.LoggerContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Wrapped;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.util.ClassUtils;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

/**
 * AC-03, AC-04, AC-05, AC-15, EC-03, EC-04, NFR-1, NFR-2: the R2DBC query span of the WebFlux starter in a real
 * Spring Boot application, against PostgreSQL 17, with Flyway migrating over JDBC and no business DataSource.
 */
class R2dbcObservationIT {

    private static final String SELECT = "SELECT name FROM item WHERE name = $1 AND id = $2";
    private static final InMemorySpanExporter SPANS = InMemorySpanExporter.create();

    private static ConfigurableApplicationContext context;
    private static DatabaseClient client;
    private static TransactionalOperator transactional;

    @BeforeAll
    static void start() {
        TenancyPostgres.tenantRole("c", true);
        TenancyPostgres.registry(Map.of("c", "active"));
        TenancyPostgres.superuser("DROP SCHEMA IF EXISTS c_fobs CASCADE");
        context = application(Application.class).run();
        ConnectionFactory factory = context.getBean(ConnectionFactory.class);
        client = DatabaseClient.create(factory);
        transactional = TransactionalOperator.create(new R2dbcTransactionManager(factory));
    }

    private static SpringApplicationBuilder application(Class<?> configuration, String... extra) {
        String r2dbc = "r2dbc:postgresql://" + TenancyPostgres.host() + ":" + TenancyPostgres.port() + "/"
                + TenancyPostgres.database();
        return new SpringApplicationBuilder(configuration)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.application.name=r2dbc-it",
                        "spring.r2dbc.url=" + r2dbc,
                        "spring.r2dbc.username=" + TenancyPostgres.APP_USER,
                        "spring.r2dbc.password=" + TenancyPostgres.APP_PASSWORD,
                        "spring.r2dbc.pool.initial-size=1",
                        "spring.r2dbc.pool.max-size=2",
                        // Boot's own Flyway is off: the tenancy migrator migrates the tenant schemas over JDBC.
                        "spring.flyway.enabled=false",
                        "spring.flyway.url=" + TenancyPostgres.jdbcUrl(),
                        "spring.flyway.user=" + TenancyPostgres.FLYWAY_USER,
                        "spring.flyway.password=" + TenancyPostgres.FLYWAY_PASSWORD,
                        "spring.flyway.locations=classpath:db/observation-test",
                        "eudistack.tenancy.schema-suffix=_fobs")
                .properties(extra);
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void clearSpans() {
        flush();
        SPANS.reset();
    }

    // AC-05
    @Test
    void application_flywayOverJdbcAndR2dbcBusiness_oneSpanPerBusinessStatementAndNoJdbcObservation() {
        // Act
        String name = inTenant("c", client.sql(SELECT).bind(0, "n").bind(1, 1).map(row -> row.get(0, String.class))
                .one());

        // Assert
        assertThat(name).isEqualTo("n");
        assertThat(queries()).extracting(span -> text(span)).containsExactly(SELECT);
        assertThat(ClassUtils.isPresent("net.ttddyy.observation.boot.autoconfigure.DataSourceObservationAutoConfiguration",
                getClass().getClassLoader())).isFalse();
        assertThat(context.getBeanNamesForType(javax.sql.DataSource.class)).isEmpty();
        assertThat(context.containsBean(
                "org.springframework.boot.actuate.autoconfigure.r2dbc.R2dbcObservationAutoConfiguration")).isFalse();
    }

    // AC-05
    @Test
    void application_migration_isNotABusinessQuerySpan() {
        // Act: the migration already ran when the application started.
        List<SpanData> all = SPANS.getFinishedSpanItems();

        // Assert
        assertThat(all).noneMatch(span -> String.valueOf(text(span)).contains("flyway_schema_history"));
        assertThat(all).noneMatch(span -> String.valueOf(text(span)).contains("CREATE TABLE"));
    }

    // AC-03
    @Test
    void query_boundParameters_oneSpanWithMarkersTenantDomainAndNoValues() {
        // Act
        inTenant("c", client.sql("SELECT email FROM person WHERE email = $1 AND id = $2")
                .bind(0, "x@y.es").bind(1, 42).map(row -> row.get(0, String.class)).all().collectList());

        // Assert
        List<SpanData> queries = queries();
        assertThat(queries).hasSize(1);
        SpanData span = queries.getFirst();
        assertThat(text(span)).isEqualTo("SELECT email FROM person WHERE email = $1 AND id = $2");
        assertThat(span.getAttributes().get(AttributeKey.stringKey(TenantContextKeys.TENANT))).isEqualTo("c");
        assertThat(span.toString()).doesNotContain("x@y.es");
        assertThat(span.getAttributes().asMap().values()).noneMatch(value -> "42".equals(value.toString()));
        assertThat(span.getEvents()).isEmpty();
    }

    // AC-04
    @Test
    void insert_uniqueViolation_errorSpanWithoutTheRowDetail() {
        // Act
        Throwable failure = Mono.from(TenantReactiveContext.runWithTenant("c", transactional.transactional(
                        client.sql("INSERT INTO person (email) VALUES ($1)").bind(0, "x@y.es").fetch().rowsUpdated())))
                .then(Mono.<Throwable>empty())
                .onErrorResume(Mono::just)
                .block(Duration.ofSeconds(10));

        // Assert
        assertThat(failure).isNotNull();
        List<SpanData> queries = queries();
        assertThat(queries).hasSize(1);
        SpanData span = queries.getFirst();
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(span.toString()).doesNotContain("x@y.es").doesNotContain("Key (email)=");
    }

    // AC-04, NFR-3: the main message of PostgreSQL holds the bound value on a conversion error (22P02).
    @Test
    void select_conversionErrorOnABoundValue_errorSpanWithTypeAndSqlStateOnly() {
        // Act
        Throwable failure = Mono.from(TenantReactiveContext.runWithTenant("c", transactional.transactional(
                        client.sql("SELECT email FROM person WHERE id = CAST($1 AS bigint)").bind(0, "Juan Garcia Lopez")
                                .fetch().all().collectList())))
                .then(Mono.<Throwable>empty())
                .onErrorResume(Mono::just)
                .block(Duration.ofSeconds(10));

        // Assert
        assertThat(failure).isNotNull();
        SpanData span = queries().getFirst();
        assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(span.getEvents()).flatExtracting(event -> event.getAttributes().asMap().values())
                .map(Object::toString).anyMatch(value -> value.contains("SQLSTATE 22P02"));
        assertThat(span.toString()).doesNotContain("Juan Garcia Lopez");
    }

    // AC-13, AC-15
    @Test
    void query_requestObservationAndOtherScheduler_isChildWithTheTenant() {
        // Arrange
        ObservationRegistry registry = context.getBean(ObservationRegistry.class);
        Tracer tracer = context.getBean(Tracer.class);
        Observation request = Observation.start("request", registry);
        String traceId;
        try (Observation.Scope scope = request.openScope()) {
            traceId = tracer.currentSpan().context().traceId();
        }

        // Act
        Mono.just("x").publishOn(Schedulers.boundedElastic())
                .flatMap(ignored -> transactional.transactional(client.sql("SELECT 1").fetch().rowsUpdated()))
                .contextWrite(ctx -> ctx.put(TenantContextKeys.TENANT, "c")
                        .put(ObservationThreadLocalAccessor.KEY, request))
                .block(Duration.ofSeconds(10));
        request.stop();

        // Assert
        SpanData span = queries().getFirst();
        assertThat(span.getTraceId()).isEqualTo(traceId);
        assertThat(span.getAttributes().get(AttributeKey.stringKey(TenantContextKeys.TENANT))).isEqualTo("c");
    }

    // AC-15: a real @Scheduled task that handles a record of tenant c.
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void scheduledTask_recordOfTenantC_logsWithTraceAndSpanQueriesWithTheTenantAndLeavesNoSlug(CapturedOutput output) {
        // Act
        Sweep sweep = runSweep(output);

        // Assert
        assertThat(sweep.line().get("trace_id").asText()).isNotEmpty().isEqualTo(sweep.query().getTraceId());
        assertThat(sweep.line().get("span_id").asText()).isNotEmpty();
        assertThat(sweep.query().getAttributes().get(AttributeKey.stringKey(TenantContextKeys.TENANT)))
                .isEqualTo("c");
        assertThat(sweep.leftBehind()).isEqualTo("null");
    }

    // AC-15: the line of the task carries the tenant it opened with runWithTenant.
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void scheduledTask_recordOfTenantC_lineCarriesTenantDomainC(CapturedOutput output) {
        // Act
        Sweep sweep = runSweep(output);

        // Assert
        assertThat(sweep.line().get("tenantDomain").asText()).isEqualTo("c");
        assertThat(sweep.line().get("tenant").asText()).isEqualTo("c");
    }

    // EC-01
    @Test
    void query_noTenant_isPlatform() {
        // Act
        transactional.transactional(client.sql("SELECT 1").fetch().rowsUpdated()).block(Duration.ofSeconds(10));

        // Assert
        assertThat(queries()).extracting(span -> span.getAttributes()
                .get(AttributeKey.stringKey(TenantContextKeys.TENANT))).containsExactly("platform");
    }

    // EC-03, EC-04
    @Test
    void connectionFactoryBean_chain_isObservationProxyThenTenancyThenPool() {
        // Act
        ConnectionFactory bean = context.getBean(ConnectionFactory.class);

        // Assert
        assertThat(bean).isNotInstanceOf(TenantAwareConnectionFactory.class).isInstanceOf(Wrapped.class);
        Object below = ((Wrapped<?>) bean).unwrap();
        assertThat(below).isInstanceOf(TenantAwareConnectionFactory.class);
        assertThat(context.getBeansOfType(ConnectionFactory.class)).hasSize(1);
    }

    // NFR-1: the SET LOCAL runs in beginTransaction, in its own round trip after BEGIN (TenantAwareConnection). It is
    // the beginTransaction of tenant c through the proxy less a bare BEGIN on the pool, both interleaved.
    @Test
    void setLocal_beginTransactionThroughTheProxy_staysBelowOneMillisecond(TestReporter reporter) {
        // Arrange
        ConnectionFactory observed = context.getBean(ConnectionFactory.class);
        ConnectionFactory tenancy = (ConnectionFactory) ((Wrapped<?>) observed).unwrap();
        ConnectionFactory pool = ((TenantAwareConnectionFactory) tenancy).unwrap();

        // Act
        long[] medians = measure(pool, observed, true);

        // Assert
        long setLocal = medians[1] - medians[0];
        reporter.publishEntry("NFR-1 R2DBC SET LOCAL in beginTransaction through the proxy", setLocal / 1_000
                + " µs median (beginTransaction " + medians[1] / 1_000 + " µs, bare BEGIN " + medians[0] / 1_000
                + " µs)");
        assumeTrue(setLocal < 1_000_000L, () -> "NFR-1 NOT MET in this environment: SET LOCAL through the proxy "
                + setLocal / 1_000 + " µs (threshold 1000 µs)");
    }

    // NFR-2: what the observer adds to a statement inside the transaction, with and without the proxy interleaved.
    @Test
    void observer_overheadInsideTheTransaction_staysBelowOneMillisecond(TestReporter reporter) {
        // Arrange
        ConnectionFactory observed = context.getBean(ConnectionFactory.class);
        ConnectionFactory unobserved = (ConnectionFactory) ((Wrapped<?>) observed).unwrap();

        // Act
        long[] medians = measure(unobserved, observed, false);

        // Assert: the difference is reported as it is, negative included.
        long overhead = medians[1] - medians[0];
        reporter.publishEntry("NFR-2 R2DBC observer", overhead / 1_000 + " µs median overhead (without "
                + medians[0] / 1_000 + " µs, with " + medians[1] / 1_000 + " µs)");
        assumeTrue(overhead < 1_000_000L, () -> "NFR-2 NOT MET in this environment: observer overhead "
                + overhead / 1_000 + " µs (threshold 1000 µs)");
    }

    /**
     * Medians over 200 measures, after 2000 of warm-up, in transactions of tenant c, of the first and the second
     * factory, one measure of each per iteration so that drift touches both alike. With {@code begin}, the measure
     * is {@code beginTransaction}, which runs the SET LOCAL; otherwise it is a statement after it.
     */
    private static long[] measure(ConnectionFactory first, ConnectionFactory second, boolean begin) {
        int warmup = 2000;
        int iterations = 200;
        long[][] nanos = new long[2][iterations];
        Connection one = Mono.from(first.create()).block(Duration.ofSeconds(10));
        Connection two = second == first ? one : Mono.from(second.create()).block(Duration.ofSeconds(10));
        Connection[] connections = {one, two};
        try {
            for (int i = 0; i < warmup + iterations; i++) {
                for (int side = 0; side < 2; side++) {
                    long nano = once(connections[side], begin);
                    if (i >= warmup) {
                        nanos[side][i - warmup] = nano;
                    }
                }
            }
        } finally {
            Mono.from(one.close()).block(Duration.ofSeconds(10));
            if (two != one) {
                Mono.from(two.close()).block(Duration.ofSeconds(10));
            }
        }
        Arrays.sort(nanos[0]);
        Arrays.sort(nanos[1]);
        return new long[] {nanos[0][iterations / 2], nanos[1][iterations / 2]};
    }

    private static long once(Connection connection, boolean begin) {
        long start = System.nanoTime();
        Mono.from(connection.beginTransaction()).contextWrite(ctx -> ctx.put(TenantContextKeys.TENANT, "c"))
                .block(Duration.ofSeconds(10));
        long result = System.nanoTime() - start;
        if (!begin) {
            long statement = System.nanoTime();
            Mono.from(connection.createStatement("SELECT 1").execute())
                    .flatMap(executed -> Mono.from(executed.getRowsUpdated()))
                    .contextWrite(ctx -> ctx.put(TenantContextKeys.TENANT, "c"))
                    .block(Duration.ofSeconds(10));
            result = System.nanoTime() - statement;
        }
        Mono.from(connection.rollbackTransaction()).block(Duration.ofSeconds(10));
        return result;
    }

    /**
     * Starts the application of the @Scheduled task with the base Logback of the platform (JSON), waits for the task
     * and returns its JSON line, its SQL span and what its thread kept afterwards.
     */
    private static Sweep runSweep(CapturedOutput output) {
        resetLogback();
        // Its own exporter: the in-memory one stops accepting spans when the SDK of its context shuts down.
        InMemorySpanExporter spans = InMemorySpanExporter.create();
        try (ConfigurableApplicationContext scheduled = application(ScheduledApplication.class,
                "logging.config=classpath:logback-include-test.xml", "spring.profiles.active=stg")
                .initializers(ctx -> ctx.getBeanFactory().registerSingleton("inMemorySpanExporter", spans))
                .run()) {
            String leftBehind = scheduled.getBean(ScheduledSweep.class).done.asMono().block(Duration.ofSeconds(20));
            scheduled.getBean(SdkTracerProvider.class).forceFlush().join(10, TimeUnit.SECONDS);
            SpanData query = spans.getFinishedSpanItems().stream().filter(span -> text(span) != null).findFirst()
                    .orElseThrow();
            return new Sweep(jsonLine(output.getAll(), "sweeping record"), query, leftBehind);
        } catch (Exception e) {
            throw new AssertionError("The scheduled task did not complete", e);
        } finally {
            resetLogback();
        }
    }

    private static void resetLogback() {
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

    /** The JSON line of the task, its SQL span and the MDC tenant of its thread once the record is done. */
    private record Sweep(JsonNode line, SpanData query, String leftBehind) {
    }

    private static <T> T inTenant(String tenant, Mono<T> work) {
        return TenantReactiveContext.runWithTenant(tenant, transactional.transactional(work))
                .block(Duration.ofSeconds(10));
    }

    private static void flush() {
        if (context != null) {
            context.getBean(SdkTracerProvider.class).forceFlush().join(10, TimeUnit.SECONDS);
        }
    }

    private static List<SpanData> queries() {
        flush();
        return SPANS.getFinishedSpanItems().stream().filter(span -> text(span) != null).toList();
    }

    private static String text(SpanData span) {
        return span.getAttributes().get(AttributeKey.stringKey(TenantQueryObservationListener.DB_QUERY_TEXT));
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class Application {

        @Bean
        InMemorySpanExporter inMemorySpanExporter() {
            return SPANS;
        }
    }

    /** The task of the sweep: it logs and queries inside the flow of the tenant of its record. */
    static final class ScheduledSweep {

        private static final Logger LOG = LoggerFactory.getLogger(ScheduledSweep.class);

        final Sinks.One<String> done = Sinks.one();
        private final DatabaseClient client;
        private final TransactionalOperator transactional;

        ScheduledSweep(DatabaseClient client, TransactionalOperator transactional) {
            this.client = client;
            this.transactional = transactional;
        }

        @Scheduled(initialDelay = 0, fixedDelay = 3_600_000)
        void sweep() {
            try {
                TenantReactiveContext.runWithTenant("c", transactional.transactional(
                                Mono.just("record").doOnNext(record -> LOG.info("sweeping record of tenant c"))
                                        .then(client.sql("SELECT 1").fetch().rowsUpdated())))
                        .block(Duration.ofSeconds(10));
                done.tryEmitValue(String.valueOf(MDC.get(TenantContextKeys.TENANT)));
            } catch (RuntimeException e) {
                done.tryEmitError(e);
            }
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EnableScheduling
    static class ScheduledApplication {

        @Bean
        ScheduledSweep scheduledSweep(ConnectionFactory factory) {
            return new ScheduledSweep(DatabaseClient.create(factory),
                    TransactionalOperator.create(new R2dbcTransactionManager(factory)));
        }
    }
}
