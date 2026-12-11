package com.eudistack.tenancy.web;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;

import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.TenantSlug;

import io.micrometer.context.ContextSnapshotFactory;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.slf4j.MDC;
import org.springframework.aop.framework.ProxyFactory;

/**
 * An {@link Executor} whose tasks run with the context of the thread that sent them (design AD-6): the Micrometer
 * snapshot ({@code traceId}, {@code spanId} and the other registered thread locals) and the tenant of {@link TenantContext}, bound again on the worker with its
 * {@code ScopedValue} and written to the MDC under {@code tenantDomain}. Everything is captured when the task is sent
 * and undone when it ends: the next task of the same (virtual) thread does not inherit it. There is no tenant
 * {@code ThreadLocal}.
 *
 * <p>The wrapper is a proxy of the executor: a subclass when the class allows it, so a bean of type
 * {@code ThreadPoolTaskExecutor} is still injected as such, or else a proxy of its interfaces. A class with public
 * {@code final} methods, such as {@code SimpleAsyncTaskExecutor} (the executor of virtual threads), gets the proxy of
 * its interfaces: a subclass would run those methods on the empty proxy instance. It works on an executor
 * that is already initialized, unlike {@code setTaskDecorator}. Every {@link Runnable} or {@link Callable} argument
 * of a method of the executor, or of a collection argument, is wrapped.
 */
public interface ContextPropagatingExecutor {

    /** Thread locals missing from the snapshot of the sender are cleared on the worker, not left from a past task. */
    ContextSnapshotFactory SNAPSHOTS = ContextSnapshotFactory.builder().clearMissing(true).build();

    /** Wraps the executor; an executor already wrapped is returned as it is. */
    @SuppressWarnings("unchecked")
    static <T extends Executor> T wrap(T executor) {
        if (executor instanceof ContextPropagatingExecutor) {
            return executor;
        }
        ProxyFactory factory = new ProxyFactory(executor);
        Class<?> type = executor.getClass();
        factory.setProxyTargetClass(Modifier.isPublic(type.getModifiers()) && !Modifier.isFinal(type.getModifiers())
                && !hasPublicFinalMethods(type));
        factory.addInterface(ContextPropagatingExecutor.class);
        factory.addAdvice(new Interceptor());
        return (T) factory.getProxy(type.getClassLoader());
    }

    /**
     * Wraps a task with the context of the calling thread. A task sent without a tenant runs without
     * {@code tenantDomain} in the MDC, whatever the worker thread had; thread locals missing from the snapshot are
     * cleared on the worker too.
     */
    static Runnable wrap(Runnable task) {
        Optional<String> tenant = TenantContext.current();
        Runnable withTenant = () -> {
            String previous = enterMdc(tenant);
            try {
                tenant.ifPresentOrElse(slug -> TenantContext.runWithTenant(slug, task), task);
            } finally {
                restore(previous);
            }
        };
        return SNAPSHOTS.captureAll().wrap(withTenant);
    }

    /** Wraps a task with the context of the calling thread, as {@link #wrap(Runnable)}. */
    static <V> Callable<V> wrap(Callable<V> task) {
        Optional<String> tenant = TenantContext.current();
        Callable<V> withTenant = () -> {
            String previous = enterMdc(tenant);
            try {
                return tenant.isPresent()
                        ? ScopedValue.where(TenantContext.CURRENT, TenantSlug.require(tenant.get())).call(task::call)
                        : task.call();
            } finally {
                restore(previous);
            }
        };
        return SNAPSHOTS.captureAll().wrap(withTenant);
    }

    private static String enterMdc(Optional<String> tenant) {
        String previous = MDC.get(TenantContextKeys.TENANT);
        tenant.ifPresentOrElse(slug -> MDC.put(TenantContextKeys.TENANT, slug),
                () -> MDC.remove(TenantContextKeys.TENANT));
        return previous;
    }

    private static boolean hasPublicFinalMethods(Class<?> type) {
        return Arrays.stream(type.getMethods())
                .filter(method -> method.getDeclaringClass() != Object.class)
                .anyMatch(method -> Modifier.isFinal(method.getModifiers())
                        && !Modifier.isStatic(method.getModifiers()));
    }

    private static void restore(String previous) {
        if (previous == null) {
            MDC.remove(TenantContextKeys.TENANT);
        } else {
            MDC.put(TenantContextKeys.TENANT, previous);
        }
    }

    /** Wraps the task arguments of every call to the executor. */
    final class Interceptor implements MethodInterceptor {

        @Override
        public Object invoke(MethodInvocation invocation) throws Throwable {
            Object[] arguments = invocation.getArguments();
            for (int i = 0; i < arguments.length; i++) {
                arguments[i] = wrapArgument(arguments[i]);
            }
            return invocation.proceed();
        }

        private static Object wrapArgument(Object argument) {
            return switch (argument) {
                case Runnable task -> wrap(task);
                case Callable<?> task -> wrap(task);
                case Collection<?> tasks when tasks.stream().anyMatch(Callable.class::isInstance) ->
                        tasks.stream().map(task -> task instanceof Callable<?> callable ? wrap(callable) : task)
                                .toList();
                case null, default -> argument;
            };
        }
    }
}
