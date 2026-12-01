package com.eudistack.tenancy;

import java.util.regex.Pattern;

/**
 * The SQL that a transaction runs after {@code BEGIN} to act as a tenant. {@code SET LOCAL} ends with the
 * transaction, on {@code COMMIT} and on {@code ROLLBACK}, so the connection goes back to the pool as the pool user.
 * Identifiers are validated before they are quoted; nothing unvalidated is concatenated.
 *
 * <p>Every {@code search_path} ends with {@code pg_temp}. A temporary table lives for the whole session, not for the
 * transaction, so one left on a pooled connection would reach the next transaction, of any tenant. Without
 * {@code pg_temp} in the path PostgreSQL searches it first, and that table would shadow a table of the same name in
 * the tenant schema; listed last, it never does.
 */
public final class TenantSessionSql {

    /** The login user of every pool: {@code LOGIN NOINHERIT}, without business privileges of its own. */
    public static final String POOL_USER = "eudistack_app_user";

    /** The user that migrates and owns the tenant schemas: {@code LOGIN}, without {@code CREATEROLE}. */
    public static final String FLYWAY_USER = "eudistack_flyway_user";

    /** A schema of the platform: {@code <slug><suffix>} or a fixed schema such as {@code cgcom_adapter}. */
    public static final Pattern SCHEMA_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{0,62}$");

    private TenantSessionSql() {
    }

    /** {@code SET LOCAL ROLE "role_tenant_<slug>"}. */
    public static String setRole(String slug) {
        return "SET LOCAL ROLE " + quote(TenantSlug.roleName(slug));
    }

    /** {@code SET LOCAL search_path TO "<schema>", public, pg_temp}. */
    public static String setSearchPath(String schema) {
        return "SET LOCAL search_path TO " + quote(requireSchema(schema)) + ", public, pg_temp";
    }

    /**
     * Both statements of a tenant transaction in one command, so that they cost a single round trip:
     * {@code SET LOCAL ROLE "role_tenant_<slug>"; SET LOCAL search_path TO "<schema>", public, pg_temp}.
     */
    public static String forTenant(String slug, String schema) {
        return setRole(slug) + "; " + setSearchPath(schema);
    }

    /**
     * {@code SET LOCAL ROLE NONE; SET LOCAL search_path TO public, pg_temp}: a transaction without tenant acts as the
     * pool user and only sees {@code public}. {@code ROLE NONE} is the pool user itself; it is set explicitly so that a
     * session {@code SET ROLE} left on the connection by a fault cannot carry a tenant role into this transaction.
     */
    public static String withoutTenant() {
        return "SET LOCAL ROLE NONE; SET LOCAL search_path TO public, pg_temp";
    }

    /**
     * Returns the schema if it is a valid schema name.
     *
     * @throws IllegalArgumentException if it is not. The message does not repeat the rejected value.
     */
    public static String requireSchema(String schema) {
        if (schema == null || !SCHEMA_PATTERN.matcher(schema).matches()) {
            throw new IllegalArgumentException("Invalid schema name: it must match " + SCHEMA_PATTERN.pattern());
        }
        return schema;
    }

    /** Quotes an identifier that has already been validated by a pattern without {@code "}. */
    static String quote(String identifier) {
        return '"' + identifier + '"';
    }
}
