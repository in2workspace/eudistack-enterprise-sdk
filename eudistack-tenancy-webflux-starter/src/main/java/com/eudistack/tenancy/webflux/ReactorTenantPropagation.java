package com.eudistack.tenancy.webflux;

import com.eudistack.tenancy.TenantContextKeys;

import io.micrometer.context.ContextRegistry;
import org.slf4j.MDC;
import org.springframework.beans.factory.InitializingBean;
import reactor.core.publisher.Hooks;

/**
 * Makes the context of a request follow it across Reactor schedulers (design AD-6): turns on Reactor's automatic
 * context propagation and registers the accessor that moves the tenant of the Reactor Context
 * ({@link TenantContextKeys#TENANT}) to the MDC. Micrometer already moves {@code traceId} and {@code spanId}. The
 * service does not need {@code spring.reactor.context-propagation=auto}; calling the hook again, or setting that
 * property too, changes nothing (ac.md EC-07).
 */
public class ReactorTenantPropagation implements InitializingBean {

    @Override
    public void afterPropertiesSet() {
        register();
    }

    /** Registers the tenant accessor and turns the hook on; idempotent. */
    public static void register() {
        // Registering the same key again replaces the accessor: there is never more than one.
        ContextRegistry.getInstance().registerThreadLocalAccessor(TenantContextKeys.TENANT,
                () -> MDC.get(TenantContextKeys.TENANT),
                value -> MDC.put(TenantContextKeys.TENANT, value),
                () -> MDC.remove(TenantContextKeys.TENANT));
        Hooks.enableAutomaticContextPropagation();
    }
}
