package com.eudistack.tenancy.web;

import java.lang.reflect.Modifier;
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
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;

/**
 * An {@link Executor} whose tasks run with the context of the thread that sent them (design AD-6): the Micrometer
 * snapshot ({@code traceId}, {@code spanId} and the other registered thread locals, through
 * {@link ContextPropagatingTaskDecorator}) and the tenant of {@link TenantContext}, bound again on the worker with its
 * {@code ScopedValue} and written to the MDC under {@code tenantDomain}. Everything is captured when the task is sent
 * and undone when it ends: the next task of the same (virtual) thread does not inherit it. There is no tenant
 * {@code ThreadLocal}.
 *
 * <p>The wrapper is a proxy of the executor: a subclass when the class allows it, so a bean of type
 * {@code ThreadPoolTaskExecutor} is still injected as such, or else a proxy of its interfaces. It works on an executor
 * that is already initialized, unlike {@code setTaskDecorator}. Every {@link Runnable} or {@link Callable} argument
 * of a method of the executor, or of a collection argument, is wrapped.
 */
public interface ContextPropagatingExecutor {

    /** Wraps the executor; an executor already wrapped is returned as it is. */
    @SuppressWarnings("unchecked")
    static <T extends Executor> T wrap(T executor) {
        if (executor instanceof ContextPropagatingExecutor) {
            return executor;
        }
        ProxyFactory factory = new ProxyFactory(executor);
        Class<?> type = executor.getClass();
        factory.setProxyTargetClass(Modifier.isPublic(type.getModifiers()) && !Modifier.isFinal(type.getModifiers()));
        factory.addInterface(ContextPropagatingExecutor.class);
        factory.addAdvice(new Interceptor());
        return (T) factory.getProxy(type.getClassLoader());
    }

    /** Wraps a task with the context of the calling thread. */
    static Runnable wrap(Runnable task) {
        Optional<String> tenant = TenantContext.current();
        Runnable withTenant = tenant.<Runnable>map(slug -> () -> runWithTenant(slug, task)).orElse(task);
        return new ContextPropagatingTaskDecorator().decorate(withTenant);
    }

    /** Wraps a task with the context of the calling thread. */
    static <V> Callable<V> wrap(Callable<V> task) {
        Optional<String> tenant = TenantContext.current();
        Callable<V> withTenant = tenant.<Callable<V>>map(slug -> () -> callWithTenant(slug, task)).orElse(task);
        return ContextSnapshotFactory.builder().build().captureAll().wrap(withTenant);
    }

    private static void runWithTenant(String slug, Runnable task) {
        String previous = MDC.get(TenantContextKeys.TENANT);
        MDC.put(TenantContextKeys.TENANT, slug);
        try {
            TenantContext.runWithTenant(slug, task);
        } finally {
            restore(previous);
        }
    }

    private static <V> V callWithTenant(String slug, Callable<V> task) throws Exception {
        String previous = MDC.get(TenantContextKeys.TENANT);
        MDC.put(TenantContextKeys.TENANT, slug);
        try {
            return ScopedValue.where(TenantContext.CURRENT, TenantSlug.require(slug)).call(task::call);
        } finally {
            restore(previous);
        }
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
