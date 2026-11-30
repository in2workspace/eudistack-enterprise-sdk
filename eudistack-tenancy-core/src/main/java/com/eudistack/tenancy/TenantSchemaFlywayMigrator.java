package com.eudistack.tenancy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.flyway.FlywayProperties;
import org.springframework.core.Ordered;

/**
 * Migrates the schema of every active tenant of this service and grants the tenant role its privileges on it.
 *
 * <p>It connects with the Flyway user ({@code spring.flyway.url}, {@code user} and {@code password}), never with the
 * credentials of the runtime pool: DDL and DML are separate users. The Flyway user creates and owns the schemas, so
 * it can grant on them without further privileges.
 *
 * <p>The tenant role, {@code role_tenant_<slug>}, and its grant to {@value TenantSessionSql#POOL_USER} are created
 * by the tenant onboarding, not here: the Flyway user has no {@code CREATEROLE}. If the role is missing, or the pool
 * user is not a member of it, the start fails for that tenant (design 1.3, AD-5).
 */
public class TenantSchemaFlywayMigrator implements ApplicationRunner, Ordered {

    private static final Logger LOG = LoggerFactory.getLogger(TenantSchemaFlywayMigrator.class);

    private static final String ACTIVE_TENANTS =
            "SELECT schema_name FROM public.tenant_registry WHERE status = 'active' ORDER BY schema_name";
    private static final String UNDEFINED_TABLE = "42P01";

    /** The audit outbox, shared by every tenant: the tenant role may only insert into it. */
    static final String AUDIT_OUTBOX = "public.audit_outbox";

    private final FlywayProperties flywayProperties;
    private final EudistackTenancyProperties tenancy;

    public TenantSchemaFlywayMigrator(FlywayProperties flywayProperties, EudistackTenancyProperties tenancy) {
        this.flywayProperties = flywayProperties;
        this.tenancy = tenancy;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public void run(ApplicationArguments args) throws SQLException {
        String url = required(flywayProperties.getUrl(), "spring.flyway.url");
        String user = required(flywayProperties.getUser(), "spring.flyway.user");
        String password = required(flywayProperties.getPassword(), "spring.flyway.password");
        tenancy.validate();

        for (Map.Entry<String, String> tenant : tenantSchemas(url, user, password).entrySet()) {
            String slug = tenant.getKey();
            String schema = tenant.getValue();
            try (Connection connection = DriverManager.getConnection(url, user, password)) {
                // Checked before migrating, so a missing role does not leave the schema migrated but not granted.
                requireRoleOfPoolUser(connection, TenantSlug.roleName(slug));
                migrate(url, user, password, schema);
                grantSchemaPrivileges(connection, slug, schema, flywayProperties.getTable());
            }
            LOG.info("Tenant schema {} migrated and granted to {}", schema, TenantSlug.roleName(slug));
        }
    }

    /** {@link #grantSchemaPrivileges(Connection, String, String, String)} with Flyway's default history table. */
    static void grantSchemaPrivileges(Connection connection, String slug, String schema) throws SQLException {
        grantSchemaPrivileges(connection, slug, schema, "flyway_schema_history");
    }

    /**
     * Grants {@code role_tenant_<slug>} usage of the schema, DML on its tables and sequences, and the same on the
     * objects that {@value TenantSessionSql#FLYWAY_USER} creates later in it, except the Flyway history table: the
     * tenant role must not be able to rewrite which migrations ran. If {@code public.audit_outbox} exists, the role
     * also gets {@code INSERT} on it, and nothing else: the outbox is shared by every tenant, and the dispatcher
     * that reads and deletes it runs as the pool user. Every statement can run again with the same result.
     *
     * <p>The role, its grant to the pool user and its {@code USAGE} on {@code public} come from the tenant
     * onboarding, not from here: the Flyway user does not own {@code public} nor has a grant option on it.
     *
     * @throws IllegalStateException    if the role does not exist or the pool user is not a member of it
     * @throws IllegalArgumentException if the schema or the history table is not a valid identifier
     * @throws SQLException             if PostgreSQL rejects a grant; nothing is swallowed
     */
    static void grantSchemaPrivileges(Connection connection, String slug, String schema, String historyTable)
            throws SQLException {
        String role = TenantSlug.roleName(slug);
        TenantSessionSql.requireSchema(schema);
        TenantSessionSql.requireSchema(historyTable);
        requireRoleOfPoolUser(connection, role);

        String quotedRole = TenantSessionSql.quote(role);
        String quotedSchema = TenantSessionSql.quote(schema);
        String flywayUser = TenantSessionSql.quote(TenantSessionSql.FLYWAY_USER);
        List<String> grants = List.of(
                "GRANT USAGE ON SCHEMA " + quotedSchema + " TO " + quotedRole,
                "GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA " + quotedSchema + " TO " + quotedRole,
                "GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA " + quotedSchema + " TO " + quotedRole,
                "ALTER DEFAULT PRIVILEGES FOR ROLE " + flywayUser + " IN SCHEMA " + quotedSchema
                        + " GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO " + quotedRole,
                "ALTER DEFAULT PRIVILEGES FOR ROLE " + flywayUser + " IN SCHEMA " + quotedSchema
                        + " GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO " + quotedRole,
                "REVOKE ALL ON TABLE " + quotedSchema + "." + TenantSessionSql.quote(historyTable)
                        + " FROM " + quotedRole);
        try (Statement statement = connection.createStatement()) {
            for (String grant : grants) {
                statement.execute(grant);
            }
            if (auditOutboxExists(connection)) {
                statement.execute("GRANT INSERT ON " + AUDIT_OUTBOX + " TO " + quotedRole);
            }
        }
    }

    /** Whether the audit outbox of the private audit starter exists; a service without audit (CGCOM) has none. */
    private static boolean auditOutboxExists(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT to_regclass('" + AUDIT_OUTBOX + "') IS NOT NULL")) {
            result.next();
            return result.getBoolean(1);
        }
    }

    private static void requireRoleOfPoolUser(Connection connection, String role) throws SQLException {
        String sql = "SELECT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = ?),"
                + " EXISTS (SELECT 1 FROM pg_auth_members m"
                + " JOIN pg_roles r ON r.oid = m.roleid JOIN pg_roles u ON u.oid = m.member"
                + " WHERE r.rolname = ? AND u.rolname = ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, role);
            statement.setString(2, role);
            statement.setString(3, TenantSessionSql.POOL_USER);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                if (!result.getBoolean(1)) {
                    throw new IllegalStateException("Role " + role
                            + " does not exist: the tenant onboarding creates it before the tenant is active");
                }
                if (!result.getBoolean(2)) {
                    throw new IllegalStateException(TenantSessionSql.POOL_USER + " is not a member of " + role
                            + ": the tenant onboarding grants it before the tenant is active");
                }
            }
        }
    }

    /** Slug to schema: the fixed tenant, or every active tenant of {@code public.tenant_registry}. */
    private Map<String, String> tenantSchemas(String url, String user, String password) throws SQLException {
        if (tenancy.isSingleTenant()) {
            return Map.of(tenancy.getFixedTenant(), tenancy.getSchemaOverride());
        }
        List<String> slugs = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(ACTIVE_TENANTS)) {
            while (result.next()) {
                slugs.add(result.getString(1));
            }
        } catch (SQLException e) {
            if (!UNDEFINED_TABLE.equals(e.getSQLState())) {
                throw e;
            }
            LOG.warn("public.tenant_registry does not exist yet: no tenant schema to migrate");
        }
        Map<String, String> schemas = new LinkedHashMap<>();
        for (String slug : slugs) {
            schemas.put(slug, tenancy.schemaFor(slug));
        }
        return schemas;
    }

    private void migrate(String url, String user, String password, String schema) {
        Flyway.configure()
                .dataSource(url, user, password)
                .schemas(schema)
                .defaultSchema(schema)
                .createSchemas(true)
                .locations(flywayProperties.getLocations().toArray(String[]::new))
                .table(flywayProperties.getTable())
                .baselineOnMigrate(flywayProperties.isBaselineOnMigrate())
                .load()
                .migrate();
    }

    private static String required(String value, String property) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(property
                    + " is required: tenant schemas are migrated with the Flyway user, not with the pool user");
        }
        return value;
    }
}
