package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantSessionSql;
import com.eudistack.tenancy.testing.TenancyPostgres;
import com.eudistack.tenancy.testing.TenancyProperties;

import io.r2dbc.pool.ConnectionPool;
import io.r2dbc.pool.ConnectionPoolConfiguration;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import io.r2dbc.spi.R2dbcException;
import io.r2dbc.spi.Result;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * The WebFlux starter against PostgreSQL 17 with the platform roles, through an R2DBC pool of a single connection
 * logged in as {@code eudistack_app_user} ({@code NOINHERIT}).
 */
class TenantAwareConnectionFactoryIT {

    private static final String INSUFFICIENT_PRIVILEGE = "42501";

    private ConnectionPool pool;
    private TenantAwareConnectionFactory factory;
    private DatabaseClient client;
    private TransactionalOperator transactional;

    @BeforeAll
    static void tenants() {
        TenancyPostgres.tenant("a", "a_flux");
        TenancyPostgres.tenant("b", "b_flux");
        TenancyPostgres.registry(Map.of("a", "active", "b", "active"));
    }

    @BeforeEach
    void pool() {
        pool = new ConnectionPool(ConnectionPoolConfiguration.builder(appUser())
                .initialSize(1)
                .maxSize(1)
                .maxAcquireTime(Duration.ofSeconds(10))
                .build());
        EudistackTenancyProperties tenancy = TenancyProperties.multiTenant("_flux");
        factory = new TenantAwareConnectionFactory(pool, tenancy);
        client = DatabaseClient.create(factory);
        transactional = TransactionalOperator.create(new R2dbcTransactionManager(factory));
    }

    @AfterEach
    void close() {
        factory.close();
    }

    // AC-04
    @Test
    void transaction_tenantAOnSchemaOfB_isRejectedWith42501() {
        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        text("SELECT name FROM item"))))
                .expectNext("a")
                .verifyComplete();

        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        text("SELECT name FROM b_flux.item"))))
                .expectErrorSatisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE))
                .verify();

        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        client.sql("INSERT INTO b_flux.item (name) VALUES ('intruder')").fetch().rowsUpdated())))
                .expectErrorSatisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE))
                .verify();
    }

    // AC-06, NFR-2
    @Test
    void create_afterCommitAndRollback_isThePoolUserAgain() {
        // Arrange
        String pid = backendPid();

        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        text("SELECT current_user::text"))))
                .expectNext("role_tenant_a")
                .verifyComplete();
        assertPoolUser(pid);

        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        text("SELECT name FROM item").then(Mono.error(new IllegalStateException("undo"))))))
                .expectErrorMessage("undo")
                .verify();
        assertPoolUser(pid);
    }

    // AC-08
    @Test
    void execute_outsideATransaction_doesNotAssumeTheRole() {
        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", text("SELECT name FROM a_flux.item")))
                .expectErrorSatisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE))
                .verify();
    }

    // EC-02
    @Test
    void transaction_withoutTenant_onlySeesPublic() {
        // Act & Assert
        StepVerifier.create(transactional.transactional(
                        text("SELECT count(*)::text FROM tenant_registry")
                                .zipWith(text("SELECT current_user::text"))
                                .zipWith(text("SELECT current_setting('search_path')"))))
                .assertNext(row -> {
                    assertThat(row.getT1().getT1()).isEqualTo("2");
                    assertThat(row.getT1().getT2()).isEqualTo(TenantSessionSql.POOL_USER);
                    assertThat(row.getT2()).isEqualTo("public, pg_temp");
                })
                .verifyComplete();

        StepVerifier.create(transactional.transactional(text("SELECT name FROM a_flux.item")))
                .expectErrorSatisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE))
                .verify();
    }

    // EC-04
    @Test
    void transaction_nextTenantOnTheSamePhysicalConnection_seesOnlyItsSchema() {
        // Arrange
        String pid = backendPid();

        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        text("SELECT name FROM item"))))
                .expectNext("a")
                .verifyComplete();
        StepVerifier.create(TenantReactiveContext.runWithTenant("b", transactional.transactional(
                        text("SELECT pg_backend_pid()::text || ':' || (SELECT name FROM item)"))))
                .expectNext(pid + ":b")
                .verifyComplete();
        StepVerifier.create(TenantReactiveContext.runWithTenant("b", transactional.transactional(
                        text("SELECT name FROM a_flux.item"))))
                .expectErrorSatisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE))
                .verify();
    }

    // F8: a temporary table lives for the session, so it stays on the pooled connection after the commit
    @Test
    void transaction_temporaryTableLeftOnTheConnection_doesNotShadowTheTenantSchema() {
        // Arrange
        String pid = backendPid();
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        client.sql("CREATE TEMPORARY TABLE item (name text)").then()
                                .then(client.sql("INSERT INTO pg_temp.item (name) VALUES ('temporary')").then()))))
                .verifyComplete();

        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("b", transactional.transactional(
                        text("SELECT pg_backend_pid()::text || ':' || (SELECT name FROM item)"))))
                .expectNext(pid + ":b")
                .verifyComplete();
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        text("SELECT (SELECT name FROM pg_temp.item) || ':' || (SELECT name FROM item)"))))
                .expectNext("temporary:a")
                .verifyComplete();
    }

    // A session SET ROLE, unlike SET LOCAL ROLE, outlives the commit
    @Test
    void transaction_withoutTenantAfterASessionSetRole_actsAsThePoolUser() {
        // Arrange
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        client.sql("SET ROLE role_tenant_a").then())))
                .verifyComplete();
        StepVerifier.create(text("SELECT current_user::text")).expectNext("role_tenant_a").verifyComplete();

        // Act & Assert
        StepVerifier.create(transactional.transactional(text("SELECT current_user::text")))
                .expectNext(TenantSessionSql.POOL_USER)
                .verifyComplete();
        StepVerifier.create(transactional.transactional(text("SELECT name FROM a_flux.item")))
                .expectErrorSatisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE))
                .verify();
    }

    // EC-05
    @Test
    void runWithTenant_jobOutsideARequest_assumesTheTenantRole() {
        // Arrange
        Mono<String> job = transactional.transactional(text("SELECT current_user || ':' || (SELECT name FROM item)"));

        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("b", job))
                .expectNext("role_tenant_b:b")
                .verifyComplete();
        StepVerifier.create(TenantReactiveContext.current()).verifyComplete();
    }

    // B1: one transaction cannot carry the work of two tenants
    @Test
    void execute_otherTenantInTheSameTransaction_failsAndRollsBack() {
        // Arrange
        String pid = backendPid();
        Mono<String> work = client.sql("INSERT INTO item (name) VALUES ('from-a')").fetch().rowsUpdated()
                .then(TenantReactiveContext.runWithTenant("b", text("SELECT name FROM item")));

        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(work)))
                .expectErrorSatisfies(e -> assertThat(e)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("'a'").hasMessageContaining("'b'"))
                .verify();

        // The insert of tenant a was rolled back and the connection is the pool user again.
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        text("SELECT count(*)::text FROM item WHERE name = 'from-a'"))))
                .expectNext("0")
                .verifyComplete();
        assertPoolUser(pid);
    }

    // EC-13: a transaction that began as tenant a cannot go on without tenant
    @Test
    void execute_noTenantAfterTenantA_failsAndRollsBack() {
        // Arrange
        Mono<String> work = client.sql("INSERT INTO item (name) VALUES ('ec13-a')").fetch().rowsUpdated()
                .then(text("SELECT count(*)::text FROM tenant_registry")
                        .contextWrite(context -> context.delete(com.eudistack.tenancy.TenantContextKeys.TENANT)));

        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(work)))
                .expectErrorSatisfies(e -> assertThat(e)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("'a'").hasMessageContaining("'none'"))
                .verify();
        StepVerifier.create(TenantReactiveContext.runWithTenant("a", transactional.transactional(
                        text("SELECT count(*)::text FROM item WHERE name = 'ec13-a'"))))
                .expectNext("0")
                .verifyComplete();
    }

    // B1: a transaction that began without tenant cannot take one later
    @Test
    void execute_tenantInsideATransactionWithoutTenant_fails() {
        // Arrange
        Mono<String> work = text("SELECT count(*)::text FROM tenant_registry")
                .then(TenantReactiveContext.runWithTenant("a", text("SELECT name FROM item")));

        // Act & Assert
        StepVerifier.create(transactional.transactional(work))
                .expectErrorSatisfies(e -> assertThat(e)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("'none'"))
                .verify();
    }

    // ES-01, NFR-2
    @Test
    void beginTransaction_setLocalFails_propagatesAndThePhysicalConnectionIsDiscarded() {
        // Arrange
        String pid = backendPid();

        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("zz", transactional.transactional(
                        text("SELECT 1::text"))))
                .expectErrorSatisfies(e -> {
                    assertThat(e).hasStackTraceContaining("role_tenant_zz");
                    // invalid_parameter_value: the role does not exist
                    assertThat(sqlState(e)).isEqualTo("22023");
                })
                .verify();

        String next = backendPid();
        assertThat(next).isNotEqualTo(pid);
        assertPoolUser(next);
    }

    // ES-01: the ROLLBACK reaches PostgreSQL before the physical connection is closed
    @Test
    void beginTransaction_setLocalFails_rollsBackOnTheRealConnection() {
        // Arrange
        java.util.concurrent.atomic.AtomicInteger rollbacks = new java.util.concurrent.atomic.AtomicInteger();
        ConnectionFactory counting = new ConnectionFactory() {
            @Override
            public org.reactivestreams.Publisher<? extends Connection> create() {
                return Mono.from(appUser().create()).map(real -> (Connection) java.lang.reflect.Proxy.newProxyInstance(
                        Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                        (proxy, method, args) -> {
                            Object result = method.invoke(real, args);
                            if ("rollbackTransaction".equals(method.getName())) {
                                return Mono.from((org.reactivestreams.Publisher<?>) result)
                                        .doOnSuccess(ignored -> rollbacks.incrementAndGet());
                            }
                            return result;
                        }));
            }

            @Override
            public io.r2dbc.spi.ConnectionFactoryMetadata getMetadata() {
                return appUser().getMetadata();
            }
        };
        EudistackTenancyProperties tenancy = TenancyProperties.multiTenant("_flux");
        TenantAwareConnectionFactory direct = new TenantAwareConnectionFactory(counting, tenancy);
        TransactionalOperator operator = TransactionalOperator.create(new R2dbcTransactionManager(direct));

        // Act & Assert
        StepVerifier.create(TenantReactiveContext.runWithTenant("zz", operator.transactional(
                        DatabaseClient.create(direct).sql("SELECT 1").fetch().rowsUpdated())))
                .expectErrorSatisfies(e -> assertThat(sqlState(e)).isEqualTo("22023"))
                .verify();
        assertThat(rollbacks).hasValue(1);
    }

    // NFR-1
    @Test
    void forTenant_openTransaction_takesLessThanOneMillisecond(TestReporter reporter) {
        // Arrange
        String sql = TenantSessionSql.forTenant("a", "a_flux");
        int warmup = 20;
        int iterations = 200;
        // Each execution is timed inside the reactive chain, as a service runs it, without a thread hand-off
        // between executions that is not the SET LOCAL.
        Mono<long[]> measurement = Mono.usingWhen(appUser().create(),
                connection -> Mono.from(connection.beginTransaction())
                        .thenMany(Flux.range(0, warmup).concatMap(i -> execute(connection, sql)))
                        .thenMany(Flux.range(0, iterations)
                                .concatMap(i -> Mono.fromSupplier(System::nanoTime)
                                        .flatMap(start -> execute(connection, sql)
                                                .then(Mono.fromSupplier(() -> System.nanoTime() - start)))))
                        .collectList()
                        .flatMap(times -> Mono.from(connection.rollbackTransaction()).thenReturn(times))
                        .map(times -> times.stream().mapToLong(Long::longValue).sorted().toArray()),
                Connection::close);
        AtomicReference<long[]> nanos = new AtomicReference<>();

        // Act
        StepVerifier.create(measurement).consumeNextWith(nanos::set).verifyComplete();

        // Assert
        long median = nanos.get()[iterations / 2];
        long p95 = nanos.get()[iterations * 95 / 100];
        reporter.publishEntry("NFR-1 R2DBC", "median " + median / 1_000 + " µs, p95 " + p95 / 1_000 + " µs");
        // Design §5.6: if the container does not reach the threshold, the test marks it (aborted, not passed) instead
        // of failing the build. CI on native Linux is the reference measure.
        assumeTrue(median < 1_000_000L, () -> "NFR-1 NOT MET in this environment: median of SET LOCAL ROLE + "
                + "SET LOCAL search_path is " + median / 1_000 + " µs (threshold 1000 µs)");
    }

    @Test
    void activeTenants_poolUser_readsTheRegistry() {
        // Act & Assert
        StepVerifier.create(new R2dbcActiveTenantRegistry(factory).activeTenants())
                .assertNext(slugs -> assertThat(slugs).contains("a", "b").doesNotContain("zz"))
                .verifyComplete();
    }

    private void assertPoolUser(String expectedPid) {
        StepVerifier.create(text("SELECT pg_backend_pid()::text || '|' || current_user || '|'"
                        + " || current_setting('search_path')"))
                .expectNext(expectedPid + "|" + TenantSessionSql.POOL_USER + "|\"$user\", public")
                .verifyComplete();
    }

    private String backendPid() {
        AtomicReference<String> pid = new AtomicReference<>();
        StepVerifier.create(text("SELECT pg_backend_pid()::text")).consumeNextWith(pid::set).verifyComplete();
        return pid.get();
    }

    private Mono<String> text(String sql) {
        return client.sql(sql).map(row -> row.get(0, String.class)).one();
    }

    private static Mono<Void> execute(Connection connection, String sql) {
        return Flux.from(connection.createStatement(sql).execute()).flatMap(Result::getRowsUpdated).then();
    }

    private static String sqlState(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof R2dbcException r2dbc) {
                return r2dbc.getSqlState();
            }
        }
        return null;
    }

    private static ConnectionFactory appUser() {
        return ConnectionFactories.get(ConnectionFactoryOptions.builder()
                .option(ConnectionFactoryOptions.DRIVER, "postgresql")
                .option(ConnectionFactoryOptions.HOST, TenancyPostgres.host())
                .option(ConnectionFactoryOptions.PORT, TenancyPostgres.port())
                .option(ConnectionFactoryOptions.DATABASE, TenancyPostgres.database())
                .option(ConnectionFactoryOptions.USER, TenancyPostgres.APP_USER)
                .option(ConnectionFactoryOptions.PASSWORD, TenancyPostgres.APP_PASSWORD)
                .build());
    }
}
