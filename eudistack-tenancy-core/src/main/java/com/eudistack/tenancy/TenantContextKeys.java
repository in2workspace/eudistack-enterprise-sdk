package com.eudistack.tenancy;

/**
 * The single key of the tenant in every context of the platform: Reactor Context, MDC and request attribute.
 * It reuses the text the services already use, {@code tenantDomain}.
 */
public final class TenantContextKeys {

    public static final String TENANT = "tenantDomain";

    private TenantContextKeys() {
    }
}
