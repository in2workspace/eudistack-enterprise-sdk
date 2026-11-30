package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantContextKeys;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

class TenantDomainWebFilterTest {

    private final AtomicInteger registryReads = new AtomicInteger();
    private final ReactiveActiveTenantRegistry registry = () -> {
        registryReads.incrementAndGet();
        return Mono.just(Set.of("acme", "sandbox"));
    };

    @BeforeAll
    static void automaticContextPropagation() {
        // As spring.reactor.context-propagation=auto does in a service; the accessor is the auto-configuration's.
        new com.eudistack.tenancy.webflux.autoconfigure.WebFluxTenancyAutoConfiguration();
        Hooks.enableAutomaticContextPropagation();
    }

    @AfterAll
    static void resetHooks() {
        Hooks.disableAutomaticContextPropagation();
    }

    // EC-09
    @Test
    void writesTheTenantOfTheHeaderInTheContextTheAttributeAndTheMdc() {
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", "Acme"));
        Seen seen = new Seen();

        filter(multiTenant()).filter(exchange, seen.chain()).block();

        assertThat(seen.context.get()).isEqualTo("acme");
        assertThat(seen.mdc.get()).isEqualTo("acme");
        assertThat((String) exchange.getAttribute(TenantContextKeys.TENANT)).isEqualTo("acme");
        assertThat(MDC.get(TenantContextKeys.TENANT)).isNull();
    }

    // EC-09
    @Test
    void usesTheHostWithoutHeader() {
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://sandbox.eudistack.net/api/x"));
        Seen seen = new Seen();

        filter(multiTenant()).filter(exchange, seen.chain()).block();

        assertThat(seen.context.get()).isEqualTo("sandbox");
    }

    // EC-11
    @Test
    void continuesWithoutTenantWhenNoneIsGiven() {
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials"));
        Seen seen = new Seen();

        filter(multiTenant()).filter(exchange, seen.chain()).block();

        assertThat(seen.called.get()).isTrue();
        assertThat(seen.context.get()).isEmpty();
        assertThat(registryReads).hasValue(0);
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    // EC-12
    @ParameterizedTest
    @ValueSource(strings = {"/health", "/health/readiness", "/info", "/prometheus"})
    void doesNotFilterOperationalPaths(String path) {
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost" + path)
                .header("X-Tenant", "does-not-exist"));
        Seen seen = new Seen();

        filter(multiTenant()).filter(exchange, seen.chain()).block();

        assertThat(seen.called.get()).isTrue();
        assertThat(registryReads).hasValue(0);
    }

    // ES-06
    @ParameterizedTest
    @ValueSource(strings = {"unknown", "<script>alert(1)</script>", "acme\",\"status\":200"})
    void answersNotFoundForAMalformedOrInactiveTenantWithoutEchoingIt(String header) {
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", header));
        Seen seen = new Seen();

        filter(multiTenant()).filter(exchange, seen.chain()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(exchange.getResponse().getHeaders().getContentType()).hasToString("application/problem+json");
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"status\":404").doesNotContain(header);
        assertThat(seen.called.get()).isFalse();
    }

    @Test
    void answersServiceUnavailableWhenTheRegistryCannotBeRead() {
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", "acme"));
        Seen seen = new Seen();
        ReactiveActiveTenantRegistry down = () -> Mono.error(new IllegalStateException("down"));

        new TenantDomainWebFilter(multiTenant(), down, 0).filter(exchange, seen.chain()).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"status\":503");
        assertThat(seen.called.get()).isFalse();
    }

    @Test
    void anErrorOfTheChainIsNotMistakenForARegistryFailure() {
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", "acme"));
        WebFilterChain failing = ex -> Mono.error(new IllegalArgumentException("business"));

        Mono<Void> result = filter(multiTenant()).filter(exchange, failing);

        org.assertj.core.api.Assertions.assertThatIllegalArgumentException().isThrownBy(result::block);
    }

    @Test
    void aSingleTenantServiceAlwaysWritesItsTenant() {
        EudistackTenancyProperties tenancy = new EudistackTenancyProperties();
        tenancy.setFixedTenant("cgcom");
        tenancy.setSchemaOverride("cgcom_adapter");
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/registrations")
                .header("X-Tenant", "acme"));
        Seen seen = new Seen();

        new TenantDomainWebFilter(tenancy, registry, 0).filter(exchange, seen.chain()).block();

        assertThat(seen.context.get()).isEqualTo("cgcom");
        assertThat(registryReads).hasValue(0);
    }

    @Test
    void exposesItsOrder() {
        assertThat(new TenantDomainWebFilter(multiTenant(), registry, -200).getOrder()).isEqualTo(-200);
    }

    private TenantDomainWebFilter filter(EudistackTenancyProperties tenancy) {
        return new TenantDomainWebFilter(tenancy, registry, 0);
    }

    private static MockServerWebExchange exchange(MockServerHttpRequest.BaseBuilder<?> request) {
        return MockServerWebExchange.from(request);
    }

    private static EudistackTenancyProperties multiTenant() {
        EudistackTenancyProperties tenancy = new EudistackTenancyProperties();
        tenancy.setSchemaSuffix("_issuer");
        return tenancy;
    }

    /** What the rest of the chain sees, on another thread. */
    private static final class Seen {
        final AtomicReference<Boolean> called = new AtomicReference<>(false);
        final AtomicReference<String> context = new AtomicReference<>();
        final AtomicReference<String> mdc = new AtomicReference<>();

        WebFilterChain chain() {
            return exchange -> Mono.deferContextual(ctx -> {
                        called.set(true);
                        context.set(TenantReactiveContext.currentOrEmpty(ctx));
                        return Mono.just(ctx);
                    })
                    .publishOn(Schedulers.boundedElastic())
                    .doOnNext(ignored -> mdc.set(MDC.get(TenantContextKeys.TENANT)))
                    .then();
        }
    }
}
