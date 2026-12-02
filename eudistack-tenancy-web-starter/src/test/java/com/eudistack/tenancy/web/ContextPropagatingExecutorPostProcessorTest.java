package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.web.autoconfigure.WebTenancyAutoConfiguration;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.aop.framework.Advised;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** AC-14, AC-15, EC-03, EC-06: an Executor bean carries the context of the sender to its tasks, and only that. */
class ContextPropagatingExecutorPostProcessorTest {

    private static final ObservationRegistry REGISTRY = ObservationRegistry.create();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TenancyCoreAutoConfiguration.class,
                    WebTenancyAutoConfiguration.class))
            .withUserConfiguration(Executors.class);

    @BeforeAll
    static void observations() {
        ObservationThreadLocalAccessor.getInstance().setObservationRegistry(REGISTRY);
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void execute_initializedPoolBean_runsWithTheTenantTheMdcAndTheObservationOfTheSender() {
        runner.run(context -> {
            // Arrange: a bean of its own type, initialized inside its @Bean method, still injectable as such.
            ThreadPoolTaskExecutor pool = context.getBean("initializedPool", ThreadPoolTaskExecutor.class);
            Observation request = Observation.start("http.server.requests", REGISTRY);

            // Act
            Seen seen = new Seen();
            try (Observation.Scope scope = request.openScope()) {
                TenantContext.runWithTenant("a", () -> pool.execute(seen::capture));
            }
            seen.await();
            request.stop();

            // Assert
            assertThat(seen.tenant).isEqualTo("a");
            assertThat(seen.mdc).isEqualTo("a");
            assertThat(seen.observation).isSameAs(request);
        });
    }

    @Test
    void wrap_simpleAsyncTaskExecutor_keepsItsFinalMethodsWorking() throws Exception {
        // Arrange: the executor of virtual threads has public final methods (review EUD-379 W3).
        SimpleAsyncTaskExecutor virtual = new SimpleAsyncTaskExecutor("v-");
        virtual.setVirtualThreads(true);
        virtual.setConcurrencyLimit(4);

        // Act
        Executor wrapped = ContextPropagatingExecutor.wrap(virtual);
        CompletableFuture<String> tenant = new CompletableFuture<>();
        TenantContext.runWithTenant("a", () -> wrapped.execute(
                () -> tenant.complete(TenantContext.current().orElse("none") + "/" + MDC.get("tenantDomain"))));

        // Assert
        assertThat(wrapped).isInstanceOf(ContextPropagatingExecutor.class)
                .isInstanceOf(AsyncTaskExecutor.class);
        assertThat(((AsyncTaskExecutor) wrapped).submit(() -> "ok").get(5,
                TimeUnit.SECONDS)).isEqualTo("ok");
        assertThat(((Advised) wrapped).isProxyTargetClass()).isFalse();
        assertThat(tenant.get(5, TimeUnit.SECONDS)).isEqualTo("a/a");
    }

    @Test
    void execute_taskWithoutTenantOnAWorkerWithAStaleMdc_runsWithoutTenantAndRestoresIt() throws Exception {
        // Arrange: something left tenantDomain in the MDC of the only worker (review EUD-379 W5).
        ExecutorService single = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            single.submit(() -> MDC.put(TenantContextKeys.TENANT, "stale")).get(5, TimeUnit.SECONDS);
            Executor wrapped = ContextPropagatingExecutor.wrap((Executor) single);
            CompletableFuture<String> seen = new CompletableFuture<>();

            // Act
            wrapped.execute(() -> seen.complete(String.valueOf(MDC.get(TenantContextKeys.TENANT))));

            // Assert
            assertThat(seen.get(5, TimeUnit.SECONDS)).isEqualTo("null");
            assertThat(single.submit(() -> MDC.get(TenantContextKeys.TENANT)).get(5, TimeUnit.SECONDS))
                    .isEqualTo("stale");
        } finally {
            single.shutdownNow();
        }
    }

    @Test
    void execute_nextTaskOnTheSameWorker_seesNoTenantNorObservation() {
        runner.run(context -> {
            // Arrange: one worker thread.
            ThreadPoolTaskExecutor pool = context.getBean("initializedPool", ThreadPoolTaskExecutor.class);
            Observation request = Observation.start("http.server.requests", REGISTRY);
            Seen first = new Seen();
            try (Observation.Scope scope = request.openScope()) {
                TenantContext.runWithTenant("a", () -> pool.execute(first::capture));
            }
            first.await();
            request.stop();

            // Act
            Seen next = new Seen();
            pool.execute(next::capture);
            next.await();

            // Assert
            assertThat(next.thread).isEqualTo(first.thread);
            assertThat(next.tenant).isNull();
            assertThat(next.mdc).isNull();
            assertThat(next.observation).isNull();
        });
    }

    @Test
    void submit_virtualThreadExecutor_propagatesAndDoesNotLeak() {
        runner.run(context -> {
            // Arrange: a final JDK class, wrapped through its interfaces.
            ExecutorService virtual = context.getBean("virtualThreads", ExecutorService.class);

            // Act
            CompletableFuture<String> withTenant = new CompletableFuture<>();
            TenantContext.runWithTenant("a", () -> virtual.submit(
                    () -> withTenant.complete(TenantContext.current().orElse(null) + "/" + mdc())));
            Future<String> without = virtual.submit(() -> TenantContext.current().orElse("none") + "/" + mdc());

            // Assert
            assertThat(withTenant.get(5, TimeUnit.SECONDS)).isEqualTo("a/a");
            assertThat(without.get(5, TimeUnit.SECONDS)).isEqualTo("none/null");
        });
    }

    @Test
    void submit_callableAndInvokeAll_runWithTheTenant() {
        runner.run(context -> {
            // Arrange
            ExecutorService virtual = context.getBean("virtualThreads", ExecutorService.class);
            Callable<String> task = () -> TenantContext.current().orElse("none") + "/" + mdc();
            Future<?>[] single = new Future<?>[1];
            List<Future<String>>[] all = new List[1];

            // Act
            TenantContext.runWithTenant("a", () -> {
                single[0] = virtual.submit(task);
                try {
                    all[0] = virtual.invokeAll(List.of(task, task));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });

            // Assert
            assertThat(single[0].get(5, TimeUnit.SECONDS)).isEqualTo("a/a");
            for (Future<String> future : all[0]) {
                assertThat(future.get(5, TimeUnit.SECONDS)).isEqualTo("a/a");
            }
        });
    }

    @Test
    void context_excludedBean_isNotWrappedAndItsTasksDoNotInheritTheTenant() {
        runner.run(context -> {
            // Arrange
            Executor excluded = context.getBean("infrastructure", Executor.class);
            CompletableFuture<String> seen = new CompletableFuture<>();

            // Act
            TenantContext.runWithTenant("a", () -> excluded.execute(
                    () -> seen.complete(TenantContext.current().orElse("none"))));

            // Assert
            assertThat(excluded).isNotInstanceOf(ContextPropagatingExecutor.class);
            assertThat(seen.get(5, TimeUnit.SECONDS)).isEqualTo("none");
        });
    }

    @Test
    void context_beanAlreadyWrappedByTheService_isWrappedOnce() {
        runner.run(context -> {
            // Act
            Executor wrapped = context.getBean("wrappedByTheService", Executor.class);

            // Assert
            assertThat(wrapped).isInstanceOf(ContextPropagatingExecutor.class);
            assertThat(((Advised) wrapped).getAdvisors()).hasSize(1);
            assertThat(ContextPropagatingExecutor.wrap(wrapped)).isSameAs(wrapped);
        });
    }

    @Test
    void context_everyExecutorBean_isWrapped() {
        runner.run(context -> {
            // Assert
            assertThat(context).hasSingleBean(ContextPropagatingExecutorPostProcessor.class);
            assertThat(context.getBean("initializedPool")).isInstanceOf(ContextPropagatingExecutor.class);
            assertThat(context.getBean("virtualThreads")).isInstanceOf(ContextPropagatingExecutor.class);
        });
    }

    @Test
    void execute_scheduledStyleTask_opensItsOwnTenantAndLeavesNothingBehind() {
        runner.run(context -> {
            // Arrange: a sweep sent without tenant opens the one of its record inside the task (AC-15).
            ThreadPoolTaskExecutor pool = context.getBean("initializedPool", ThreadPoolTaskExecutor.class);
            Seen sweep = new Seen();
            pool.execute(() -> TenantContext.runWithTenant("a", sweep::capture));
            sweep.await();

            // Act
            Seen after = new Seen();
            pool.execute(after::capture);
            after.await();

            // Assert
            assertThat(sweep.tenant).isEqualTo("a");
            assertThat(after.tenant).isNull();
        });
    }

    private static String mdc() {
        return MDC.get(TenantContextKeys.TENANT);
    }

    /** What a task saw on its worker thread. */
    static final class Seen {

        private final CompletableFuture<Void> done = new CompletableFuture<>();
        volatile String tenant;
        volatile String mdc;
        volatile Observation observation;
        volatile Thread thread;

        void capture() {
            tenant = TenantContext.current().orElse(null);
            mdc = MDC.get(TenantContextKeys.TENANT);
            observation = Optional.ofNullable(REGISTRY.getCurrentObservation()).orElse(null);
            thread = Thread.currentThread();
            done.complete(null);
        }

        void await() throws Exception {
            done.get(5, TimeUnit.SECONDS);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Executors {

        @Bean
        ThreadPoolTaskExecutor initializedPool() {
            // As BackChannelLogoutExecutorConfig of the verifier: initialize() inside the @Bean method.
            ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
            pool.setCorePoolSize(1);
            pool.setMaxPoolSize(1);
            pool.initialize();
            return pool;
        }

        @Bean(destroyMethod = "shutdownNow")
        ExecutorService virtualThreads() {
            return java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        }

        @Bean(destroyMethod = "shutdownNow")
        @ExcludeFromContextPropagation
        ExecutorService infrastructure() {
            return java.util.concurrent.Executors.newSingleThreadExecutor();
        }

        @Bean(destroyMethod = "shutdownNow")
        Executor wrappedByTheService() {
            return ContextPropagatingExecutor.wrap(java.util.concurrent.Executors.newSingleThreadExecutor());
        }
    }
}
