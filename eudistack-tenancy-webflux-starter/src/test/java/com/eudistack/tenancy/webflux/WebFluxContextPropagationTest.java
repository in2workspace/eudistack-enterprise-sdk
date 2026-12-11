package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import com.eudistack.observability.EudistackObservabilityEnvironmentPostProcessor;
import com.eudistack.observability.autoconfigure.ObservabilityAutoConfiguration;
import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.autoconfigure.TenancyCoreAutoConfiguration;
import com.eudistack.tenancy.webflux.autoconfigure.WebFluxTenancyAutoConfiguration;

import io.micrometer.context.ContextRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.autoconfigure.observation.ObservationAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.opentelemetry.OpenTelemetryAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryEventPublisherBeansApplicationListener;
import org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.reactor.ReactorAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * AC-13, EC-07: the auto-configuration of the starter, started with the observation and the tracer of Spring Boot, is
 * what makes the trace and the tenant of a request follow it across schedulers.
 */
class WebFluxContextPropagationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> {
                // What SpringApplication does through spring.factories: the OpenTelemetry context fills the MDC.
                OpenTelemetryEventPublisherBeansApplicationListener.addWrapper();
                context.addApplicationListener(new OpenTelemetryEventPublisherBeansApplicationListener());
                new EudistackObservabilityEnvironmentPostProcessor()
                        .postProcessEnvironment(context.getEnvironment(), new SpringApplication());
            })
            .withConfiguration(AutoConfigurations.of(
                    TenancyCoreAutoConfiguration.class,
                    WebFluxTenancyAutoConfiguration.class,
                    ObservabilityAutoConfiguration.class,
                    ObservationAutoConfiguration.class,
                    OpenTelemetryAutoConfiguration.class,
                    MicrometerTracingAutoConfiguration.class,
                    OpenTelemetryTracingAutoConfiguration.class))
            .withPropertyValues("spring.application.name=propagation-test");

    @BeforeEach
    void withoutThePropagationOfAService() {
        // The service has not turned the hook on nor registered the accessor: only the starter will.
        Hooks.disableAutomaticContextPropagation();
        ContextRegistry.getInstance().removeThreadLocalAccessor(TenantContextKeys.TENANT);
    }

    @AfterEach
    void resetHooks() {
        Hooks.disableAutomaticContextPropagation();
        MDC.clear();
    }

    // AC-13
    @Test
    void publishOn_requestOfTenantAWithTrace_lineCarriesTraceIdSpanIdAndTenantWithoutReactorProperty() {
        // Arrange: without the starter the tenant does not cross the scheduler.
        String without = Mono.just("x").publishOn(Schedulers.boundedElastic())
                .map(ignored -> String.valueOf(MDC.get(TenantContextKeys.TENANT)))
                .contextWrite(ctx -> ctx.put(TenantContextKeys.TENANT, "a")).block(Duration.ofSeconds(10));
        assertThat(without).isEqualTo("null");

        runner.run(context -> {
            // Arrange: neither the property nor a hook of the service.
            assertThat(context.getEnvironment().getProperty("spring.reactor.context-propagation")).isNull();

            // Act & Assert
            assertRequestFollowsTheFlow(context);
            assertThat(ContextRegistry.getInstance().getThreadLocalAccessors().stream()
                    .filter(accessor -> TenantContextKeys.TENANT.equals(accessor.key()))).hasSize(1);
        });
    }

    // EC-07
    @Test
    void publishOn_servicePropertyContextPropagationAuto_sameResultAndOneAccessor() {
        runner.withConfiguration(AutoConfigurations.of(ReactorAutoConfiguration.class))
                .withPropertyValues("spring.reactor.context-propagation=auto")
                .run(context -> {
                    // Act & Assert
                    assertRequestFollowsTheFlow(context);
                    assertThat(ContextRegistry.getInstance().getThreadLocalAccessors().stream()
                            .filter(accessor -> TenantContextKeys.TENANT.equals(accessor.key()))).hasSize(1);
                });
    }

    // EC-07
    @Test
    void publishOn_serviceCallsTheHookItselfBeforeStarting_sameResult() {
        // Arrange
        Hooks.enableAutomaticContextPropagation();

        runner.run(context -> {
            // Act & Assert
            assertRequestFollowsTheFlow(context);
        });
    }

    /**
     * A request of tenant a with an active trace; the flow changes to boundedElastic and "logs a line", which is the
     * MDC the line is written from (traceId and spanId for trace_id and span_id, and tenantDomain).
     */
    private static void assertRequestFollowsTheFlow(AssertableApplicationContext context) {
        // Arrange
        ObservationRegistry registry = context.getBean(ObservationRegistry.class);
        Tracer tracer = context.getBean(Tracer.class);
        Observation request = Observation.start("http.server.requests", registry);
        String traceId;
        String spanId;
        try (Observation.Scope scope = request.openScope()) {
            traceId = tracer.currentSpan().context().traceId();
            spanId = tracer.currentSpan().context().spanId();
        }

        // Act
        String line = Mono.just("x")
                .publishOn(Schedulers.boundedElastic())
                .map(ignored -> MDC.get("traceId") + "/" + MDC.get("spanId") + "/"
                        + MDC.get(TenantContextKeys.TENANT))
                .contextWrite(ctx -> ctx.put(TenantContextKeys.TENANT, "a")
                        .put(ObservationThreadLocalAccessor.KEY, request))
                .block(Duration.ofSeconds(10));
        request.stop();

        // Assert
        assertThat(line).isEqualTo(traceId + "/" + spanId + "/a");
    }
}
