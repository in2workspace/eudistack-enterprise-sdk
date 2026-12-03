package com.eudistack.tenancy.webflux;

import java.util.Set;

import reactor.core.publisher.Mono;

/**
 * The active tenant slugs of {@code public.tenant_registry}. The {@code Mono} fails if the registry cannot be read;
 * the filter answers 503 then.
 */
@FunctionalInterface
public interface ReactiveActiveTenantRegistry {

    Mono<Set<String>> activeTenants();
}
