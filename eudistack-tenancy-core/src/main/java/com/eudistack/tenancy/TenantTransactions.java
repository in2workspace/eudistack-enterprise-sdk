package com.eudistack.tenancy;

import java.util.Objects;

/**
 * A transaction belongs to the tenant it began with. Both starters check every later statement of the transaction
 * against the tenant of the context and fail before reaching the database if it changed: a transaction opened outside
 * {@code runWithTenant}, or one that crosses into another tenant's {@code runWithTenant}, cannot carry the work of
 * several tenants under the role of the first one.
 */
public final class TenantTransactions {

    /** The value that stands for "no tenant" in the checks. */
    public static final String NO_TENANT = "";

    private TenantTransactions() {
    }

    /**
     * Fails if the tenant of the context is not the one the transaction began with.
     *
     * @param applied the tenant the transaction assumed, or {@link #NO_TENANT}
     * @param current the tenant of the context now, or {@link #NO_TENANT}
     * @throws IllegalStateException if they differ
     */
    public static void requireSameTenant(String applied, String current) {
        if (!Objects.equals(applied, current)) {
            throw mismatch(applied, current);
        }
    }

    /** The error of a statement whose tenant is not the tenant of its transaction. */
    public static IllegalStateException mismatch(String applied, String current) {
        return new IllegalStateException("The transaction began as tenant '" + describe(applied)
                + "' and the context now has '" + describe(current)
                + "': open one transaction per tenant, inside runWithTenant");
    }

    private static String describe(String tenant) {
        return tenant == null || tenant.isEmpty() ? "none" : tenant;
    }
}
