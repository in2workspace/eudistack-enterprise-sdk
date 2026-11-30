package com.eudistack.tenancy;

import java.util.regex.Pattern;

/**
 * Tenant slug of the platform ({@code public.tenant_registry.schema_name}) and the name of its PostgreSQL role.
 * Every value that reaches SQL goes through {@link #require(String)} first.
 */
public final class TenantSlug {

    /** A lower-case letter followed by up to 50 letters, digits, {@code _} or {@code -}. */
    public static final Pattern PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{0,50}$");

    private static final String ROLE_PREFIX = "role_tenant_";

    private TenantSlug() {
    }

    /**
     * Returns the slug if it is valid.
     *
     * @throws IllegalArgumentException if the slug is null or does not match {@link #PATTERN}. The message does
     *                                  not repeat the rejected value.
     */
    public static String require(String slug) {
        if (slug == null || !PATTERN.matcher(slug).matches()) {
            throw new IllegalArgumentException("Invalid tenant slug: it must match " + PATTERN.pattern());
        }
        return slug;
    }

    /** Whether the value is a valid slug. */
    public static boolean isValid(String slug) {
        return slug != null && PATTERN.matcher(slug).matches();
    }

    /** The role of the tenant, {@code role_tenant_<slug>}, unquoted. */
    public static String roleName(String slug) {
        return ROLE_PREFIX + require(slug);
    }
}
