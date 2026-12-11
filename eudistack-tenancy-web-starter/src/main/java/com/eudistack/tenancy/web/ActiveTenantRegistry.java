package com.eudistack.tenancy.web;

/**
 * Whether a tenant slug is active in {@code public.tenant_registry}. An implementation throws if the registry cannot
 * be read; the filter answers 503 then.
 */
@FunctionalInterface
public interface ActiveTenantRegistry {

    boolean isActive(String slug);
}
