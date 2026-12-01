package com.eudistack.tenancy.web;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an {@link java.util.concurrent.Executor} bean that must not be wrapped by
 * {@link ContextPropagatingExecutorPostProcessor}: an infrastructure executor whose tasks must not inherit the tenant,
 * the trace or the MDC of the thread that sends them (design §8). Put it on the {@code @Bean} method or on the class.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface ExcludeFromContextPropagation {
}
