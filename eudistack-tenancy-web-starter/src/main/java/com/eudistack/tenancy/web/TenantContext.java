package com.eudistack.tenancy.web;

import java.util.Optional;

import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.TenantSlug;

import org.slf4j.MDC;

/**
 * The tenant of the current call, in a {@link ScopedValue}: immutable and bound to the call, never leaked to the next
 * task of a (virtual) thread. The tenant filter binds it for a request. Work that does not enter through the filter,
 * such as a scheduled sweep, binds it with {@link #runWithTenant(String, Runnable)} and opens its transaction inside.
 *
 * <p>A {@code ScopedValue} does not cross to another thread by itself: work handed to an executor has to bind it
 * again with {@link #runWithTenant(String, Runnable)}.
 */
public final class TenantContext {

    public static final ScopedValue<String> CURRENT = ScopedValue.newInstance();

    private TenantContext() {
    }

    /** The tenant of the current call, if one is bound. */
    public static Optional<String> current() {
        return CURRENT.isBound() ? Optional.of(CURRENT.get()) : Optional.empty();
    }

    /**
     * Runs the task with the tenant bound, and with it in the MDC under {@code tenantDomain} so its log lines carry
     * it (ac.md AC-15); the MDC entry of the thread is put back when the task ends. Open the transaction inside the
     * task, not before.
     *
     * @throws IllegalArgumentException if the slug is not valid
     */
    public static void runWithTenant(String slug, Runnable task) {
        String tenant = TenantSlug.require(slug);
        String previous = MDC.get(TenantContextKeys.TENANT);
        MDC.put(TenantContextKeys.TENANT, tenant);
        try {
            ScopedValue.where(CURRENT, tenant).run(task);
        } finally {
            if (previous == null) {
                MDC.remove(TenantContextKeys.TENANT);
            } else {
                MDC.put(TenantContextKeys.TENANT, previous);
            }
        }
    }
}
