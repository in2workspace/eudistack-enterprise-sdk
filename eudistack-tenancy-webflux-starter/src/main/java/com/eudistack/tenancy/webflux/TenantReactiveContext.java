package com.eudistack.tenancy.webflux;

import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.TenantSlug;

import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;

/**
 * The tenant in the Reactor Context, under {@link TenantContextKeys#TENANT}. The web filter writes it for a request.
 * A scheduled job or a listener wraps its flow with {@link #runWithTenant(String, Mono)}, outside the
 * {@code TransactionalOperator}, so that the transaction sees the tenant when it begins.
 */
public final class TenantReactiveContext {

    private TenantReactiveContext() {
    }

    /**
     * The flow with the tenant in its context. Wrap the transactional flow, not a part of it:
     * {@code runWithTenant(slug, operator.transactional(work))}.
     *
     * @throws IllegalArgumentException if the slug is not valid
     */
    public static <T> Mono<T> runWithTenant(String slug, Mono<T> flow) {
        String tenant = TenantSlug.require(slug);
        return flow.contextWrite(context -> context.put(TenantContextKeys.TENANT, tenant));
    }

    /** The tenant of the subscriber's context, or an empty {@code Mono}. */
    public static Mono<String> current() {
        return Mono.deferContextual(context -> Mono.justOrEmpty(currentOrEmpty(context)).filter(t -> !t.isEmpty()));
    }

    /** The tenant of a context, or an empty string. */
    public static String currentOrEmpty(ContextView context) {
        return context.<Object>getOrEmpty(TenantContextKeys.TENANT)
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .orElse("");
    }
}
