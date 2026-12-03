package com.eudistack.tenancy.web;

import java.util.concurrent.Executor;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * Wraps every {@link Executor} bean in a {@link ContextPropagatingExecutor} once it is created (design AD-6), so a
 * task sent to it keeps the trace, the MDC and the tenant of the sender. It runs after the {@code @Bean} method, so
 * it also covers an executor that calls {@code initialize()} inside that method. Beans already wrapped, and beans
 * marked with {@link ExcludeFromContextPropagation}, are left as they are.
 */
public final class ContextPropagatingExecutorPostProcessor implements BeanPostProcessor, BeanFactoryAware {

    private ListableBeanFactory beanFactory;

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
        this.beanFactory = beanFactory instanceof ListableBeanFactory listable ? listable : null;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!(bean instanceof Executor executor) || bean instanceof ContextPropagatingExecutor || excluded(bean,
                beanName)) {
            return bean;
        }
        return ContextPropagatingExecutor.wrap(executor);
    }

    private boolean excluded(Object bean, String beanName) {
        if (bean.getClass().isAnnotationPresent(ExcludeFromContextPropagation.class)) {
            return true;
        }
        return beanFactory != null && beanFactory.containsBeanDefinition(beanName)
                && beanFactory.findAnnotationOnBean(beanName, ExcludeFromContextPropagation.class) != null;
    }
}
