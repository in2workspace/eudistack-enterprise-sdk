package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantSessionSql;
import com.eudistack.tenancy.testing.TenancyPostgres;
import com.eudistack.tenancy.testing.TenancyProperties;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The Servlet starter against PostgreSQL 17 with the platform roles, through a Hikari pool of a single connection
 * logged in as {@code eudistack_app_user} ({@code NOINHERIT}).
 */
class TenantAwareDataSourceIT {

    private static final String INSUFFICIENT_PRIVILEGE = "42501";

    private HikariDataSource pool;
    private AtomicInteger setLocalCount;
    private List<String> trace;
    private TenantAwareDataSource dataSource;

    @BeforeAll
    static void tenants() {
        TenancyPostgres.tenant("a", "a_web");
        TenancyPostgres.tenant("b", "b_web");
        TenancyPostgres.registry(Map.of("a", "active", "b", "active"));
    }

    @BeforeEach
    void pool() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(TenancyPostgres.jdbcUrl());
        config.setUsername(TenancyPostgres.APP_USER);
        config.setPassword(TenancyPostgres.APP_PASSWORD);
        config.setMaximumPoolSize(1);
        pool = new HikariDataSource(config);
        setLocalCount = new AtomicInteger();
        trace = Collections.synchronizedList(new ArrayList<>());
        EudistackTenancyProperties tenancy = TenancyProperties.multiTenant("_web");
        dataSource = new TenantAwareDataSource(counting(pool, setLocalCount, trace), tenancy);
    }

    @AfterEach
    void close() {
        pool.close();
    }

    // AC-03
    @Test
    void transaction_tenantAOnSchemaOfB_isRejectedWith42501() {
        // Arrange
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));

        // Act & Assert
        TenantContext.runWithTenant("a", () -> {
            assertThat(transaction.<String>execute(status -> jdbc.queryForObject("SELECT name FROM item", String.class)))
                    .isEqualTo("a");
            assertThatThrownBy(() -> transaction.execute(status ->
                    jdbc.queryForObject("SELECT name FROM b_web.item", String.class)))
                    .rootCause().satisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE));
            assertThatThrownBy(() -> transaction.execute(status ->
                    jdbc.update("INSERT INTO b_web.item (name) VALUES ('intruder')")))
                    .rootCause().satisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE));
        });
    }

    // AC-05, NFR-2
    @Test
    void getConnection_afterCommitAndRollback_isThePoolUserAgain() throws Exception {
        // Arrange
        int pid = backendPid();

        // Act & Assert
        inTenant("a", () -> {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                assertThat(single(connection, "SELECT current_user")).isEqualTo("role_tenant_a");
                connection.commit();
                connection.setAutoCommit(true);
            }
            assertPoolUser(pid);

            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                assertThat(single(connection, "SELECT name FROM item")).isEqualTo("a");
                connection.rollback();
                connection.setAutoCommit(true);
            }
            assertPoolUser(pid);
        });
    }

    // AC-07
    @Test
    void createStatement_autocommit_doesNotAssumeTheRole() {
        // Act
        inTenant("a", () -> {
            try (Connection connection = dataSource.getConnection()) {
                assertThatThrownBy(() -> single(connection, "SELECT name FROM a_web.item"))
                        .satisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE));
            }
        });

        // Assert
        assertThat(setLocalCount).hasValue(0);
    }

    // EC-03
    @Test
    void transaction_withoutTenant_onlySeesPublic() throws Exception {
        // Act & Assert
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            assertThat(single(connection, "SELECT count(*) FROM tenant_registry")).isEqualTo("2");
            assertThat(single(connection, "SELECT current_user")).isEqualTo(TenantSessionSql.POOL_USER);
            assertThat(single(connection, "SELECT current_setting('search_path')")).isEqualTo("public, pg_temp");
            assertThatThrownBy(() -> single(connection, "SELECT name FROM a_web.item"))
                    .satisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE));
            connection.rollback();
        }
    }

    // EC-04
    @Test
    void transaction_nextTenantOnTheSamePhysicalConnection_seesOnlyItsSchema() throws Exception {
        // Arrange
        int pid = backendPid();
        inTenant("a", () -> inTransaction(connection -> assertThat(single(connection, "SELECT name FROM item"))
                .isEqualTo("a")));

        // Act & Assert
        inTenant("b", () -> {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                assertThat(single(connection, "SELECT pg_backend_pid()")).isEqualTo(String.valueOf(pid));
                assertThat(single(connection, "SELECT name FROM item")).isEqualTo("b");
                assertThatThrownBy(() -> single(connection, "SELECT name FROM a_web.item"))
                        .satisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE));
                connection.rollback();
                connection.setAutoCommit(true);
            }
        });
    }

    // F8: a temporary table lives for the session, so it stays on the pooled connection after the commit
    @Test
    void transaction_temporaryTableLeftOnTheConnection_doesNotShadowTheTenantSchema() throws Exception {
        // Arrange
        int pid = backendPid();
        inTenant("a", () -> inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TEMPORARY TABLE item (name text)");
                statement.execute("INSERT INTO pg_temp.item (name) VALUES ('temporary')");
            }
        }));

        // Act & Assert
        inTenant("b", () -> inTransaction(connection -> {
            assertThat(single(connection, "SELECT pg_backend_pid()")).isEqualTo(String.valueOf(pid));
            assertThat(single(connection, "SELECT name FROM item")).isEqualTo("b");
        }));
        inTenant("a", () -> inTransaction(connection -> {
            assertThat(single(connection, "SELECT name FROM pg_temp.item")).isEqualTo("temporary");
            assertThat(single(connection, "SELECT name FROM item")).isEqualTo("a");
        }));
    }

    // A session SET ROLE, unlike SET LOCAL ROLE, outlives the commit
    @Test
    void transaction_withoutTenantAfterASessionSetRole_actsAsThePoolUser() throws Exception {
        // Arrange
        inTenant("a", () -> inTransaction(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET ROLE role_tenant_a");
            }
        }));
        try (Connection connection = dataSource.getConnection()) {
            assertThat(single(connection, "SELECT current_user")).isEqualTo("role_tenant_a");
        }

        // Act & Assert
        inTransaction(connection -> {
            assertThat(single(connection, "SELECT current_user")).isEqualTo(TenantSessionSql.POOL_USER);
            assertThatThrownBy(() -> single(connection, "SELECT name FROM a_web.item"))
                    .satisfies(e -> assertThat(sqlState(e)).isEqualTo(INSUFFICIENT_PRIVILEGE));
        });
    }

    // EC-05
    @Test
    void runWithTenant_jobOutsideARequest_assumesTheTenantRole() {
        // Arrange
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));

        // Act
        TenantContext.runWithTenant("b", () -> assertThat(transaction.<String>execute(status ->
                jdbc.queryForObject("SELECT current_user || ':' || (SELECT name FROM item)", String.class)))
                .isEqualTo("role_tenant_b:b"));

        // Assert
        assertThat(TenantContext.current()).isEmpty();
    }

    // EC-06
    @Test
    void prepareStatement_severalInOneTransaction_assumesTheRoleOnceBeforeTheFirst() {
        // Act & Assert
        inTenant("a", () -> {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                for (int i = 0; i < 3; i++) {
                    try (PreparedStatement statement = connection.prepareStatement("SELECT name FROM item")) {
                        statement.executeQuery().close();
                    }
                }
                connection.setAutoCommit(false);
                assertThat(trace).containsExactly(
                        TenantSessionSql.forTenant("a", "a_web"),
                        "prepare SELECT name FROM item",
                        "prepare SELECT name FROM item",
                        "prepare SELECT name FROM item");

                connection.setAutoCommit(true);
                connection.setAutoCommit(false);
                trace.clear();
                try (PreparedStatement statement = connection.prepareStatement("SELECT name FROM item")) {
                    statement.executeQuery().close();
                }
                assertThat(trace).containsExactly(TenantSessionSql.forTenant("a", "a_web"),
                        "prepare SELECT name FROM item");

                connection.commit();
                single(connection, "SELECT name FROM item");
                assertThat(setLocalCount).hasValue(3);
                connection.rollback();
                connection.setAutoCommit(true);
            }
        });
    }

    // B1: one transaction cannot carry the work of two tenants
    @Test
    void prepareStatement_otherTenantInTheSameTransaction_throwsBeforeReachingTheDatabase() {
        // Arrange
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));

        // Act & Assert
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            TenantContext.runWithTenant("a", () ->
                    assertThat(jdbc.queryForObject("SELECT name FROM item", String.class)).isEqualTo("a"));
            TenantContext.runWithTenant("b", () -> jdbc.queryForObject("SELECT name FROM item", String.class));
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'a'").hasMessageContaining("'b'");
        // Only the SET LOCAL of the first tenant reached the database; nothing ran as tenant b.
        assertThat(trace).containsExactly(TenantSessionSql.forTenant("a", "a_web"));
    }

    // EC-13: a transaction that began as tenant a cannot go on without tenant, and it is rolled back
    @Test
    void prepareStatement_noTenantAfterTenantA_throwsAndTheTransactionIsRolledBack() {
        // Arrange
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));

        // Act & Assert
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            TenantContext.runWithTenant("a", () -> jdbc.update("INSERT INTO item (name) VALUES ('ec13-a')"));
            jdbc.queryForObject("SELECT count(*) FROM tenant_registry", Integer.class);
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'a'").hasMessageContaining("'none'");

        TenantContext.runWithTenant("a", () -> assertThat(transaction.<Integer>execute(status ->
                jdbc.queryForObject("SELECT count(*) FROM item WHERE name = 'ec13-a'", Integer.class)))
                .isZero());
    }

    // B1: a transaction that began without tenant cannot take one later
    @Test
    void prepareStatement_tenantAfterAStatementWithoutTenant_throws() {
        // Arrange
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));

        // Act & Assert
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT count(*) FROM tenant_registry", Integer.class);
            TenantContext.runWithTenant("a", () -> jdbc.queryForObject("SELECT name FROM item", String.class));
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'none'");
    }

    // ES-02, NFR-2
    @Test
    void prepareStatement_setLocalFails_throwsAndThePhysicalConnectionIsEvicted() throws Exception {
        // Arrange
        int pid = backendPid();

        // Act
        inTenant("zz", () -> {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                assertThatThrownBy(() -> connection.prepareStatement("SELECT 1"))
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("role_tenant_zz")
                        // invalid_parameter_value: the role does not exist
                        .satisfies(e -> assertThat(sqlState(e)).isEqualTo("22023"));
            } catch (SQLException expectedOnCloseOfAnAbortedConnection) {
                // Hikari reports the aborted connection on close and evicts it.
            }
        });

        // Assert
        assertThat(backendPid()).isNotEqualTo(pid);
        assertPoolUser(backendPid());
    }

    // NFR-1
    @Test
    void forTenant_openTransaction_takesLessThanOneMillisecond(TestReporter reporter) throws Exception {
        // Arrange
        int warmup = 20;
        int iterations = 200;
        long[] nanos = new long[iterations];
        // The command TenantConnection runs: both SET LOCAL in a single round trip.
        String sql = TenantSessionSql.forTenant("a", "a_web");

        // Act
        try (Connection connection = TenancyPostgres.appConnection(); Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            for (int i = 0; i < warmup; i++) {
                statement.execute(sql);
            }
            for (int i = 0; i < iterations; i++) {
                long start = System.nanoTime();
                statement.execute(sql);
                nanos[i] = System.nanoTime() - start;
            }
            connection.rollback();
        }

        // Assert
        Arrays.sort(nanos);
        long median = nanos[iterations / 2];
        long p95 = nanos[iterations * 95 / 100];
        reporter.publishEntry("NFR-1 JDBC", "median " + median / 1_000 + " µs, p95 " + p95 / 1_000 + " µs");
        // Design §5.6: if the container does not reach the threshold, the test marks it (aborted, not passed) instead
        // of failing the build. CI on native Linux is the reference measure.
        assumeTrue(median < 1_000_000L, () -> "NFR-1 NOT MET in this environment: median of SET LOCAL ROLE + "
                + "SET LOCAL search_path is " + median / 1_000 + " µs (threshold 1000 µs)");
    }

    @Test
    void isActive_poolUser_readsTheRegistry() {
        // Act
        JdbcActiveTenantRegistry registry = new JdbcActiveTenantRegistry(dataSource);

        // Assert
        assertThat(registry.isActive("a")).isTrue();
        assertThat(registry.isActive("zz")).isFalse();
    }

    private void assertPoolUser(int expectedPid) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            assertThat(single(connection, "SELECT pg_backend_pid()")).isEqualTo(String.valueOf(expectedPid));
            assertThat(single(connection, "SELECT current_user")).isEqualTo(TenantSessionSql.POOL_USER);
            assertThat(single(connection, "SELECT current_setting('search_path')")).isEqualTo("\"$user\", public");
        }
    }

    private int backendPid() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            return Integer.parseInt(single(connection, "SELECT pg_backend_pid()"));
        }
    }

    private void inTransaction(SqlConsumer work) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            work.accept(connection);
            connection.commit();
            connection.setAutoCommit(true);
        }
    }

    private static String single(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    private static String sqlState(Throwable e) {
        return e instanceof SQLException sql ? sql.getSQLState() : null;
    }

    private static void inTenant(String slug, SqlWork work) {
        TenantContext.runWithTenant(slug, () -> {
            try {
                work.run();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** The pool, counting the {@code SET LOCAL} statements and tracing, in order, what reaches it. */
    private static DataSource counting(DataSource pool, AtomicInteger count, List<String> trace) {
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    Object result = invoke(method, pool, args);
                    if (result instanceof Connection connection) {
                        return countingConnection(connection, count, trace);
                    }
                    return result;
                });
    }

    private static Connection countingConnection(Connection connection, AtomicInteger count, List<String> trace) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if ("prepareStatement".equals(method.getName()) && args[0] instanceof String sql) {
                        trace.add("prepare " + sql);
                    }
                    Object result = invoke(method, connection, args);
                    if (result instanceof Statement statement && !(result instanceof PreparedStatement)) {
                        return Proxy.newProxyInstance(Statement.class.getClassLoader(),
                                new Class<?>[] {Statement.class}, (p, m, a) -> {
                                    if ("execute".equals(m.getName()) && a != null && a.length == 1
                                            && a[0] instanceof String sql && sql.startsWith("SET LOCAL")) {
                                        count.incrementAndGet();
                                        trace.add(sql);
                                    }
                                    return invoke(m, statement, a);
                                });
                    }
                    return result;
                });
    }

    private static Object invoke(java.lang.reflect.Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        }
    }

    @FunctionalInterface
    private interface SqlWork {
        void run() throws SQLException;
    }

    @FunctionalInterface
    private interface SqlConsumer {
        void accept(Connection connection) throws SQLException;
    }
}
