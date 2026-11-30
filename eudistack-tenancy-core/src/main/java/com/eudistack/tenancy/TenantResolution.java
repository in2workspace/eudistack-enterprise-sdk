package com.eudistack.tenancy;

/**
 * What {@link TenantResolver} decided for a request: the tenant slug and the HTTP status the filter applies.
 *
 * @param slug   the tenant slug when {@code status} is {@link #OK}, otherwise null
 * @param status {@link #OK} to continue with the tenant, {@link #BAD_REQUEST} for a missing or malformed tenant,
 *               {@link #NOT_FOUND} for a tenant that does not exist or is not active
 */
public record TenantResolution(String slug, int status) {

    public static final int OK = 200;
    public static final int BAD_REQUEST = 400;
    public static final int NOT_FOUND = 404;

    static TenantResolution tenant(String slug) {
        return new TenantResolution(slug, OK);
    }

    static TenantResolution rejected(int status) {
        return new TenantResolution(null, status);
    }

    /** Whether the request continues with {@link #slug()} in the context. */
    public boolean isResolved() {
        return status == OK;
    }
}
