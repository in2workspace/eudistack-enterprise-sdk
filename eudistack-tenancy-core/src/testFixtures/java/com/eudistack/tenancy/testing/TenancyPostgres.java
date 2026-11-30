package com.eudistack.tenancy.testing;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;

import org.testcontainers.containers.PostgreSQLContainer;

/**
 * One PostgreSQL 17 for the integration tests of the repository, with the platform roles of the isolation model:
 * {@code eudistack_flyway_user} (DDL, owner of the tenant schemas), {@code eudistack_app_user} ({@code LOGIN
 * NOINHERIT}, the pool user) and {@code public.tenant_registry}. The tenant roles are created as the onboarding
 * does: {@code role_tenant_<slug>} {@code NOLOGIN}, granted to the pool user.
 */
public final class TenancyPostgres {

    public static final String FLYWAY_USER = "eudistack_flyway_user";
    public static final String FLYWAY_PASSWORD = "flyway-secret";
    public static final String APP_USER = "eudistack_app_user";
    public static final String APP_PASSWORD = "app-secret";

    private static final PostgreSQLContainer<?> CONTAINER = new PostgreSQLContainer<>("postgres:17-alpine");

    static {
        CONTAINER.start();
        superuser("""
                CREATE ROLE eudistack_flyway_user LOGIN PASSWORD 'flyway-secret';
                CREATE ROLE eudistack_app_user LOGIN NOINHERIT PASSWORD 'app-secret';
                GRANT CREATE ON DATABASE "%s" TO eudistack_flyway_user;
                REVOKE ALL ON SCHEMA public FROM PUBLIC;
                GRANT USAGE ON SCHEMA public TO eudistack_app_user, eudistack_flyway_user;
                CREATE TABLE public.tenant_registry (schema_name TEXT PRIMARY KEY, status TEXT NOT NULL);
                GRANT SELECT ON public.tenant_registry TO eudistack_app_user, eudistack_flyway_user;
                """.formatted(CONTAINER.getDatabaseName()));
    }

    private TenancyPostgres() {
    }

    public static String jdbcUrl() {
        return CONTAINER.getJdbcUrl();
    }

    public static String host() {
        return CONTAINER.getHost();
    }

    public static int port() {
        return CONTAINER.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT);
    }

    public static String database() {
        return CONTAINER.getDatabaseName();
    }

    /** A connection of the pool user, outside any pool. */
    public static Connection appConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl(), APP_USER, APP_PASSWORD);
    }

    /** Runs SQL as the superuser of the container (the platform administrator). */
    public static void superuser(String sql) {
        execute(CONTAINER.getUsername(), CONTAINER.getPassword(), sql);
    }

    /** Runs SQL as the Flyway user. */
    public static void flyway(String sql) {
        execute(FLYWAY_USER, FLYWAY_PASSWORD, sql);
    }

    /** Leaves exactly these tenants in {@code public.tenant_registry}, slug to status. */
    public static void registry(Map<String, String> tenants) {
        superuser("DELETE FROM public.tenant_registry");
        try (Connection connection = DriverManager.getConnection(jdbcUrl(), CONTAINER.getUsername(),
                CONTAINER.getPassword());
             PreparedStatement insert = connection.prepareStatement(
                     "INSERT INTO public.tenant_registry (schema_name, status) VALUES (?, ?)")) {
            for (Map.Entry<String, String> tenant : tenants.entrySet()) {
                insert.setString(1, tenant.getKey());
                insert.setString(2, tenant.getValue());
                insert.addBatch();
            }
            insert.executeBatch();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Creates {@code role_tenant_<slug>} as the onboarding does, with {@code USAGE} on {@code public}, optionally
     * granted to the pool user.
     */
    public static void tenantRole(String slug, boolean grantedToPoolUser) {
        String role = "role_tenant_" + slug;
        superuser("""
                DO $$ BEGIN
                  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '%1$s') THEN
                    CREATE ROLE "%1$s" NOLOGIN;
                  END IF;
                END $$;
                """.formatted(role));
        superuser("GRANT USAGE ON SCHEMA public TO \"%s\"".formatted(role));
        if (grantedToPoolUser) {
            superuser("GRANT \"%s\" TO eudistack_app_user".formatted(role));
        }
    }

    /**
     * Creates or drops {@code public.audit_outbox}, owned by the Flyway user as the platform cut-over leaves it, with
     * the full DML for the pool user that runs the dispatcher. Like the private audit starter's table, its key is a
     * UUID: there is no sequence, so {@code INSERT} is the only privilege a producer needs.
     */
    public static void auditOutbox(boolean exists) {
        if (!exists) {
            superuser("DROP TABLE IF EXISTS public.audit_outbox");
            return;
        }
        superuser("""
                CREATE TABLE IF NOT EXISTS public.audit_outbox (
                    id UUID PRIMARY KEY, event_id UUID NOT NULL UNIQUE, payload JSONB NOT NULL);
                ALTER TABLE public.audit_outbox OWNER TO eudistack_flyway_user;
                GRANT SELECT, INSERT, UPDATE, DELETE ON public.audit_outbox TO eudistack_app_user;
                """);
    }

    /**
     * A tenant ready to serve: role granted to the pool user, schema owned by the Flyway user with an {@code item}
     * table holding one row named after the slug, and the tenant privileges on it.
     */
    public static void tenant(String slug, String schema) {
        tenantRole(slug, true);
        String role = "role_tenant_" + slug;
        flyway("""
                CREATE SCHEMA IF NOT EXISTS "%1$s";
                CREATE TABLE IF NOT EXISTS "%1$s".item (id BIGSERIAL PRIMARY KEY, name TEXT NOT NULL);
                DELETE FROM "%1$s".item;
                INSERT INTO "%1$s".item (name) VALUES ('%3$s');
                GRANT USAGE ON SCHEMA "%1$s" TO "%2$s";
                GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA "%1$s" TO "%2$s";
                GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA "%1$s" TO "%2$s";
                """.formatted(schema, role, slug));
    }

    private static void execute(String user, String password, String sql) {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(), user, password);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
