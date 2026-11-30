package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.eudistack.tenancy.testing.TenancyPostgres;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.autoconfigure.flyway.FlywayProperties;

class TenantSchemaFlywayMigratorIT {

    private static final String SUFFIX = "_mig";

    @BeforeEach
    void cleanDatabase() {
        TenancyPostgres.superuser("""
                DROP SCHEMA IF EXISTS a_mig, c_mig, d_mig, e_mig, zz_mig, cgcom_adapter, foreign_owned CASCADE;
                """);
        TenancyPostgres.registry(Map.of());
        TenancyPostgres.auditOutbox(false);
    }

    // AC-09
    @Test
    void run_twice_leavesTheSamePrivilegesAndNoneOnTheHistory() throws Exception {
        // Arrange
        TenancyPostgres.tenantRole("a", true);
        TenancyPostgres.registry(Map.of("a", "active"));
        TenantSchemaFlywayMigrator migrator = migrator(multiTenant());

        migrator.run(new DefaultApplicationArguments());
        List<String> afterFirst = privileges("a_mig");
        migrator.run(new DefaultApplicationArguments());

        // Act
        List<String> afterSecond = privileges("a_mig");

        // Assert
        assertThat(afterSecond).isEqualTo(afterFirst);
        assertThat(String.join("\n", afterFirst))
                .contains("schema|a_mig|").contains("role_tenant_a=U/")
                .contains("r|item|").contains("r|note|").contains("role_tenant_a=arwd/")
                .contains("S|item_id_seq|").contains("role_tenant_a=rwU/")
                .contains("default:r").contains("default:S");
        // W5: the tenant role cannot rewrite which migrations ran.
        assertThat(afterFirst).filteredOn(line -> line.startsWith("r|flyway_schema_history|"))
                .singleElement().asString().doesNotContain("role_tenant_a");
    }

    // AC-09
    @Test
    void run_activeTenant_tenantRoleReadsAndWritesTheMigratedTables() throws Exception {
        // Arrange
        TenancyPostgres.tenantRole("a", true);
        TenancyPostgres.registry(Map.of("a", "active"));

        migrator(multiTenant()).run(new DefaultApplicationArguments());

        // Act & Assert
        try (Connection connection = TenancyPostgres.appConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute(TenantSessionSql.setRole("a"));
                statement.execute(TenantSessionSql.setSearchPath("a_mig"));
                statement.executeUpdate("INSERT INTO item (name) VALUES ('x')");
                statement.executeUpdate("INSERT INTO note (body) VALUES ('y')");
                try (ResultSet result = statement.executeQuery("SELECT count(*) FROM item")) {
                    result.next();
                    assertThat(result.getInt(1)).isEqualTo(1);
                }
            }
            connection.commit();
        }
    }

    // EC-08
    @Test
    void run_activeAndInactiveTenants_migratesOnlyActiveAsTheFlywayUser() throws Exception {
        // Arrange
        TenancyPostgres.tenantRole("a", true);
        TenancyPostgres.tenantRole("c", true);
        TenancyPostgres.registry(Map.of("a", "active", "c", "inactive"));

        // Act
        migrator(multiTenant()).run(new DefaultApplicationArguments());

        // Assert
        assertThat(schemaOwner("a_mig")).isEqualTo(TenancyPostgres.FLYWAY_USER);
        assertThat(tableOwner("a_mig", "item")).isEqualTo(TenancyPostgres.FLYWAY_USER);
        // The grantor of every privilege of the tenant role is the Flyway user.
        assertThat(String.join("\n", privileges("a_mig")))
                .contains("role_tenant_a=U/eudistack_flyway_user")
                .contains("role_tenant_a=arwd/eudistack_flyway_user");
        assertThat(schemaOwner("c_mig")).isNull();
    }

    // EC-08
    @Test
    void run_noActiveTenant_migratesNothing() throws Exception {
        // Act
        migrator(multiTenant()).run(new DefaultApplicationArguments());

        // Assert
        assertThat(schemaOwner("a_mig")).isNull();
    }

    // EC-07
    @Test
    void run_singleTenant_migratesOnlyTheFixedSchemaWithoutReadingTheRegistry() throws Exception {
        // Arrange
        TenancyPostgres.tenantRole("cgcom", true);
        // An active tenant without role: reading the registry would make the run fail.
        TenancyPostgres.registry(Map.of("zz", "active"));
        EudistackTenancyProperties tenancy = new EudistackTenancyProperties();
        tenancy.setFixedTenant("cgcom");
        tenancy.setSchemaOverride("cgcom_adapter");

        // Act
        migrator(tenancy).run(new DefaultApplicationArguments());

        // Assert
        assertThat(schemaOwner("cgcom_adapter")).isEqualTo(TenancyPostgres.FLYWAY_USER);
        assertThat(String.join("\n", privileges("cgcom_adapter"))).contains("role_tenant_cgcom=arwd/");
        assertThat(schemaOwner("zz_mig")).isNull();
    }

    // ES-03
    @Test
    void run_tenantRoleMissing_failsBeforeMigratingAndDoesNotCreateIt() throws Exception {
        // Arrange
        TenancyPostgres.registry(Map.of("d", "active"));
        TenantSchemaFlywayMigrator migrator = migrator(multiTenant());

        // Act & Assert
        assertThatIllegalStateException()
                .isThrownBy(() -> migrator.run(new DefaultApplicationArguments()))
                .withMessageContaining("role_tenant_d")
                .withMessageContaining("does not exist");
        assertThat(roleExists("role_tenant_d")).isFalse();
        assertThat(schemaOwner("d_mig")).isNull();
    }

    // ES-03
    @Test
    void run_poolUserNotMember_failsAndDoesNotGrantTheRole() throws Exception {
        // Arrange
        TenancyPostgres.tenantRole("e", false);
        TenancyPostgres.registry(Map.of("e", "active"));
        TenantSchemaFlywayMigrator migrator = migrator(multiTenant());

        // Act & Assert
        assertThatIllegalStateException()
                .isThrownBy(() -> migrator.run(new DefaultApplicationArguments()))
                .withMessageContaining("role_tenant_e")
                .withMessageContaining("is not a member");
        assertThat(isMember("role_tenant_e")).isFalse();
    }

    // EC-16
    @Test
    void run_auditOutboxExists_grantsTheTenantRoleOnlyInsertOnIt() throws Exception {
        // Arrange
        TenancyPostgres.tenantRole("a", true);
        TenancyPostgres.registry(Map.of("a", "active"));
        TenancyPostgres.auditOutbox(true);
        TenantSchemaFlywayMigrator migrator = migrator(multiTenant());

        // Act
        migrator.run(new DefaultApplicationArguments());
        String afterFirst = outboxAcl();
        migrator.run(new DefaultApplicationArguments());

        // Assert
        assertThat(outboxAcl()).isEqualTo(afterFirst).contains("role_tenant_a=a/eudistack_flyway_user");
        try (Connection connection = TenancyPostgres.appConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute(TenantSessionSql.forTenant("a", "a_mig"));
                assertThat(statement.executeUpdate("INSERT INTO public.audit_outbox (id, event_id, payload)"
                        + " VALUES (gen_random_uuid(), gen_random_uuid(), '{}')"))
                        .isEqualTo(1);
                assertThatThrownBy(() -> statement.executeUpdate("DELETE FROM public.audit_outbox"))
                        .isInstanceOf(SQLException.class)
                        .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
            }
            connection.rollback();
        }
    }

    // EC-16
    @Test
    void run_noAuditOutbox_migratesAndGrantsTheSchemaWithoutIt() throws Exception {
        // Arrange
        TenancyPostgres.tenantRole("a", true);
        TenancyPostgres.registry(Map.of("a", "active"));

        // Act
        migrator(multiTenant()).run(new DefaultApplicationArguments());

        // Assert
        assertThat(String.join("\n", privileges("a_mig"))).contains("role_tenant_a=arwd/eudistack_flyway_user");
        assertThat(single("SELECT to_regclass(?)::text", "public.audit_outbox")).isNull();
    }

    // EC-16: USAGE on public comes from the onboarding, never from the Flyway user
    @Test
    void run_any_doesNotGrantUsageOnPublic() throws Exception {
        // Arrange
        TenancyPostgres.tenantRole("a", true);
        TenancyPostgres.registry(Map.of("a", "active"));
        TenancyPostgres.auditOutbox(true);

        // Act
        migrator(multiTenant()).run(new DefaultApplicationArguments());

        // Assert
        assertThat(single("SELECT nspacl::text FROM pg_namespace WHERE nspname = ?", "public"))
                .contains("role_tenant_a=U/")
                .doesNotContain("role_tenant_a=U/eudistack_flyway_user");
    }

    // ES-03: a GRANT that PostgreSQL rejects is not swallowed
    @Test
    void grantSchemaPrivileges_schemaOfAnotherOwner_throwsThePostgresError() throws Exception {
        // Arrange
        TenancyPostgres.tenantRole("a", true);
        TenancyPostgres.superuser("CREATE SCHEMA foreign_owned; CREATE TABLE foreign_owned.t (id INT);");

        // Act & Assert
        try (Connection connection = admin()) {
            assertThatThrownBy(() -> TenantSchemaFlywayMigrator.grantSchemaPrivileges(connection, "a", "foreign_owned"))
                    .isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
        }
    }

    private static TenantSchemaFlywayMigrator migrator(EudistackTenancyProperties tenancy) {
        FlywayProperties flyway = new FlywayProperties();
        flyway.setUrl(TenancyPostgres.jdbcUrl());
        flyway.setUser(TenancyPostgres.FLYWAY_USER);
        flyway.setPassword(TenancyPostgres.FLYWAY_PASSWORD);
        flyway.setLocations(List.of("classpath:db/tenant-test"));
        return new TenantSchemaFlywayMigrator(flyway, tenancy);
    }

    private static EudistackTenancyProperties multiTenant() {
        EudistackTenancyProperties tenancy = new EudistackTenancyProperties();
        tenancy.setSchemaSuffix(SUFFIX);
        return tenancy;
    }

    /** ACL of the schema, of its tables and sequences, and its default privileges, one line each. */
    private static List<String> privileges(String schema) throws SQLException {
        String sql = """
                SELECT 'schema' AS kind, nspname AS name, coalesce(nspacl::text, '') AS acl
                  FROM pg_namespace WHERE nspname = ?
                UNION ALL
                SELECT c.relkind::text, c.relname, coalesce(c.relacl::text, '')
                  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                 WHERE n.nspname = ? AND c.relkind IN ('r', 'S')
                UNION ALL
                SELECT 'default:' || d.defaclobjtype::text, '', d.defaclacl::text
                  FROM pg_default_acl d JOIN pg_namespace n ON n.oid = d.defaclnamespace
                 WHERE n.nspname = ?
                ORDER BY 1, 2
                """;
        List<String> lines = new ArrayList<>();
        try (Connection connection = admin(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, schema);
            statement.setString(2, schema);
            statement.setString(3, schema);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    lines.add(result.getString(1) + "|" + result.getString(2) + "|" + result.getString(3));
                }
            }
        }
        return lines;
    }

    private static String outboxAcl() throws SQLException {
        return single("SELECT relacl::text FROM pg_class WHERE oid = to_regclass(?)", "public.audit_outbox");
    }

    private static String schemaOwner(String schema) throws SQLException {
        return single("SELECT pg_get_userbyid(nspowner) FROM pg_namespace WHERE nspname = ?", schema);
    }

    private static String tableOwner(String schema, String table) throws SQLException {
        try (Connection connection = admin(); PreparedStatement statement = connection.prepareStatement(
                "SELECT tableowner FROM pg_tables WHERE schemaname = ? AND tablename = ?")) {
            statement.setString(1, schema);
            statement.setString(2, table);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }

    private static boolean roleExists(String role) throws SQLException {
        return single("SELECT rolname FROM pg_roles WHERE rolname = ?", role) != null;
    }

    private static boolean isMember(String role) throws SQLException {
        return single("SELECT u.rolname FROM pg_auth_members m JOIN pg_roles r ON r.oid = m.roleid"
                + " JOIN pg_roles u ON u.oid = m.member WHERE r.rolname = ?", role) != null;
    }

    private static String single(String sql, String parameter) throws SQLException {
        try (Connection connection = admin(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, parameter);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }

    private static Connection admin() throws SQLException {
        return DriverManager.getConnection(TenancyPostgres.jdbcUrl(), TenancyPostgres.FLYWAY_USER,
                TenancyPostgres.FLYWAY_PASSWORD);
    }
}
