package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import com.eudistack.tenancy.TenantContextKeys;

import io.micrometer.context.ContextRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** AC-13, EC-07: the tenant and the observation follow the request across schedulers. */
class ReactorTenantPropagationTest {

    private static final ObservationRegistry REGISTRY = ObservationRegistry.create();

    @BeforeAll
    static void register() {
        // What the auto-configuration does, without spring.reactor.context-propagation in the service.
        new ReactorTenantPropagation().afterPropertiesSet();
        ObservationThreadLocalAccessor.getInstance().setObservationRegistry(REGISTRY);
    }

    @AfterAll
    static void resetHooks() {
        Hooks.disableAutomaticContextPropagation();
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void publishOn_tenantInTheReactorContext_reachesTheMdcOfTheOtherThread() {
        // Act
        String seen = Mono.just("x")
                .publishOn(Schedulers.boundedElastic())
                .map(ignored -> MDC.get(TenantContextKeys.TENANT))
                .contextWrite(context -> context.put(TenantContextKeys.TENANT, "a"))
                .block();

        // Assert
        assertThat(seen).isEqualTo("a");
    }

    @Test
    void publishOn_observationInTheReactorContext_isCurrentOnTheOtherThread() {
        // Arrange: the observation carries traceId and spanId when Micrometer Tracing is present.
        Observation request = Observation.start("http.server.requests", REGISTRY);

        // Act
        Observation seen = Mono.just("x")
                .publishOn(Schedulers.boundedElastic())
                .map(ignored -> Optional.ofNullable(REGISTRY.getCurrentObservation()))
                .contextWrite(context -> context.put(ObservationThreadLocalAccessor.KEY, request))
                .block()
                .orElse(null);
        request.stop();

        // Assert
        assertThat(seen).isSameAs(request);
    }

    @Test
    void publishOn_afterTheRequest_theWorkerKeepsNoTenant() {
        // Arrange
        Mono.just("x").publishOn(Schedulers.single())
                .contextWrite(context -> context.put(TenantContextKeys.TENANT, "a")).block();

        // Act
        String next = Mono.just("y").publishOn(Schedulers.single())
                .map(ignored -> Optional.ofNullable(MDC.get(TenantContextKeys.TENANT)).orElse("none"))
                .block();

        // Assert
        assertThat(next).isEqualTo("none");
    }

    @Test
    void register_calledAgain_keepsOneAccessorAndTheSameResult() {
        // Act
        ReactorTenantPropagation.register();
        Hooks.enableAutomaticContextPropagation();
        String seen = Mono.just("x")
                .publishOn(Schedulers.parallel())
                .map(ignored -> MDC.get(TenantContextKeys.TENANT))
                .contextWrite(context -> context.put(TenantContextKeys.TENANT, "b"))
                .block();

        // Assert
        assertThat(seen).isEqualTo("b");
        assertThat(ContextRegistry.getInstance().getThreadLocalAccessors().stream()
                .filter(accessor -> TenantContextKeys.TENANT.equals(accessor.key()))).hasSize(1);
    }
}
