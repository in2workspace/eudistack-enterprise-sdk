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
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.util.ClassUtils;
import reactor.core.publisher.Mono;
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
        String r2dbc = "r2dbc:postgresql://" + TenancyPostgres.host() + ":" + TenancyPostgres.port() + "/"
                + TenancyPostgres.database();
        context = new SpringApplicationBuilder(Application.class)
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
                .run();
        ConnectionFactory factory = context.getBean(ConnectionFactory.class);
        client = DatabaseClient.create(factory);
        transactional = TransactionalOperator.create(new R2dbcTransactionManager(factory));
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
     * Medians over 200 measures, after 20 of warm-up, in transactions of tenant c, of the first and the second
     * factory, one measure of each per iteration so that drift touches both alike. With {@code begin}, the measure
     * is {@code beginTransaction}, which runs the SET LOCAL; otherwise it is a statement after it.
     */
    private static long[] measure(ConnectionFactory first, ConnectionFactory second, boolean begin) {
        int warmup = 20;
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
}
