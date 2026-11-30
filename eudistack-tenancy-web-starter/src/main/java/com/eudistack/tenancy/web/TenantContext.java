package com.eudistack.tenancy.web;

import java.util.Optional;

import com.eudistack.tenancy.TenantSlug;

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
     * Runs the task with the tenant bound. Open the transaction inside the task, not before.
     *
     * @throws IllegalArgumentException if the slug is not valid
     */
    public static void runWithTenant(String slug, Runnable task) {
        ScopedValue.where(CURRENT, TenantSlug.require(slug)).run(task);
    }
}
