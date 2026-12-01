package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.testing.TenancyProperties;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

class TenantDomainWebFilterTest {

    private final AtomicInteger registryReads = new AtomicInteger();
    private final ReactiveActiveTenantRegistry registry = () -> {
        registryReads.incrementAndGet();
        return Mono.just(Set.of("acme", "sandbox", "cgcom"));
    };

    @BeforeAll
    static void automaticContextPropagation() {
        // What the auto-configuration does through its ReactorTenantPropagation bean.
        ReactorTenantPropagation.register();
    }

    @AfterAll
    static void resetHooks() {
        Hooks.disableAutomaticContextPropagation();
    }

    // AC-12
    @Test
    void filter_serverObservation_carriesTheTenantForTheRootSpan() {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", "acme"));
        ServerRequestObservationContext observation = new ServerRequestObservationContext(exchange.getRequest(),
                exchange.getResponse(), exchange.getAttributes());
        exchange.getAttributes().put(ServerRequestObservationContext.CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE,
                observation);

        // Act
        StepVerifier.create(filter(multiTenant()).filter(exchange, new Seen().chain())).verifyComplete();

        // Assert
        assertThat((String) observation.get(TenantContextKeys.TENANT)).isEqualTo("acme");
    }

    // EC-09
    @Test
    void filter_headerTenant_writesContextAttributeAndMdc() {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", " acme "));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(filter(multiTenant()).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(seen.context.get()).isEqualTo("acme");
        assertThat(seen.mdc.get()).isEqualTo("acme");
        assertThat((String) exchange.getAttribute(TenantContextKeys.TENANT)).isEqualTo("acme");
        assertThat(MDC.get(TenantContextKeys.TENANT)).isNull();
    }

    // EC-09
    @Test
    void filter_noHeader_usesTheHostSubdomain() {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://sandbox.eudistack.net/api/x"));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(filter(multiTenant()).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(seen.context.get()).isEqualTo("sandbox");
    }

    // EC-11
    @ParameterizedTest
    @ValueSource(strings = {"localhost", "eudistack.net", "10.0.0.1"})
    void filter_noTenantOnABusinessPath_returns400(String host) {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://" + host + "/api/credentials"));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(filter(multiTenant()).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(exchange.getResponse().getHeaders().getContentType()).hasToString("application/problem+json");
        assertThat(body(exchange)).contains("\"status\":400");
        assertThat(seen.called.get()).isFalse();
        assertThat(registryReads).hasValue(0);
    }

    // EC-12
    @ParameterizedTest
    @ValueSource(strings = {"/health", "/health/readiness", "/info", "/prometheus", "/actuator/health",
        "/.well-known/openid-configuration"})
    void filter_excludedPath_continuesWithoutTenantNorRegistry(String path) {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost" + path)
                .header("X-Tenant", "does-not-exist"));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(filter(multiTenant()).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(seen.called.get()).isTrue();
        assertThat(seen.context.get()).isEmpty();
        assertThat(registryReads).hasValue(0);
    }

    // ES-06
    @ParameterizedTest
    @ValueSource(strings = {"<script>alert(1)</script>", "acme\",\"status\":200", "1acme", "Acme"})
    void filter_malformedTenant_returns400WithoutEcho(String header) {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", header));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(filter(multiTenant()).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(exchange)).contains("\"status\":400").doesNotContain(header);
        assertThat(seen.called.get()).isFalse();
        assertThat(registryReads).hasValue(0);
    }

    // EC-12
    @Test
    void filter_customExcludePaths_replaceTheDefaults() {
        // Arrange
        EudistackTenancyProperties tenancy =
                TenancyProperties.multiTenant("_issuer", true, java.util.List.of("/public/**"));
        MockServerWebExchange publicExchange = exchange(MockServerHttpRequest.get("http://localhost/public/x"));
        MockServerWebExchange healthExchange = exchange(MockServerHttpRequest.get("http://localhost/health"));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(filter(tenancy).filter(publicExchange, seen.chain())).verifyComplete();
        StepVerifier.create(filter(tenancy).filter(healthExchange, new Seen().chain())).verifyComplete();

        // Assert
        assertThat(seen.called.get()).isTrue();
        assertThat(publicExchange.getResponse().getStatusCode()).isNull();
        assertThat(healthExchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    // EC-12
    @ParameterizedTest
    @ValueSource(strings = {"/health/../api", "/health/%2e%2e/api", "/health;x=1"})
    void filter_pathThatOnlyLooksExcluded_isFiltered(String path) {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost" + path));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(filter(multiTenant()).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(seen.called.get()).isFalse();
    }

    // ES-06
    @Test
    void filter_noHeaderAndMalformedSubdomain_returns400() {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://1acme.eudistack.net/api/x"));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(filter(multiTenant()).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(seen.called.get()).isFalse();
        assertThat(registryReads).hasValue(0);
    }

    // EC-15
    @Test
    void filter_singleTenantNotActive_returns404() {
        // Arrange
        EudistackTenancyProperties tenancy = TenancyProperties.singleTenant("dormant", "dormant_adapter");
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/registrations"));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(new TenantDomainWebFilter(tenancy, registry).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(seen.called.get()).isFalse();
    }

    // ES-07
    @Test
    void filter_unknownOrInactiveTenant_returns404WithoutEcho() {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", "unknown-tenant"));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(filter(multiTenant()).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(exchange.getResponse().getHeaders().getContentType()).hasToString("application/problem+json");
        assertThat(body(exchange))
                .contains("\"status\":404").doesNotContain("unknown-tenant");
        assertThat(seen.called.get()).isFalse();
    }

    @Test
    void filter_validateRegistryOff_writesAWellFormedTenantWithoutTheRegistry() {
        // Arrange
        EudistackTenancyProperties tenancy = TenancyProperties.multiTenant("_issuer", false, null);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", "unknown-tenant"));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(filter(tenancy).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(seen.context.get()).isEqualTo("unknown-tenant");
        assertThat(registryReads).hasValue(0);
    }

    @Test
    void filter_registryUnreadable_returns503() {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", "acme"));
        Seen seen = new Seen();
        ReactiveActiveTenantRegistry down = () -> Mono.error(new IllegalStateException("down"));

        // Act
        StepVerifier.create(new TenantDomainWebFilter(multiTenant(), down).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getHeaders().getContentType()).hasToString("application/problem+json");
        assertThat(body(exchange)).contains("\"status\":503");
        assertThat(seen.called.get()).isFalse();
    }

    @Test
    void filter_chainFails_propagatesTheChainError() {
        // Arrange
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/credentials")
                .header("X-Tenant", "acme"));
        WebFilterChain failing = ex -> Mono.error(new IllegalArgumentException("business"));

        // Act
        Mono<Void> result = filter(multiTenant()).filter(exchange, failing);

        // Assert
        StepVerifier.create(result).expectError(IllegalArgumentException.class).verify();
    }

    @Test
    void filter_singleTenant_writesTheFixedTenantAfterValidatingIt() {
        // Arrange
        EudistackTenancyProperties tenancy = TenancyProperties.singleTenant("cgcom", "cgcom_adapter");
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("http://localhost/api/registrations")
                .header("X-Tenant", "acme"));
        Seen seen = new Seen();

        // Act
        StepVerifier.create(new TenantDomainWebFilter(tenancy, registry).filter(exchange, seen.chain())).verifyComplete();

        // Assert
        assertThat(seen.context.get()).isEqualTo("cgcom");
        assertThat(registryReads).hasValue(1);
    }

    @Test
    void getOrder_always_runsBeforeSpringSecurity() {
        // Act & Assert
        assertThat(filter(multiTenant()).getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 10).isLessThan(-100);
    }

    private TenantDomainWebFilter filter(EudistackTenancyProperties tenancy) {
        return new TenantDomainWebFilter(tenancy, registry);
    }

    /** The body the filter wrote, read without blocking. */
    private static String body(MockServerWebExchange exchange) {
        AtomicReference<String> body = new AtomicReference<>();
        StepVerifier.create(exchange.getResponse().getBodyAsString())
                .consumeNextWith(body::set)
                .verifyComplete();
        return body.get();
    }

    private static MockServerWebExchange exchange(MockServerHttpRequest.BaseBuilder<?> request) {
        return MockServerWebExchange.from(request);
    }

    private static EudistackTenancyProperties multiTenant() {
        return TenancyProperties.multiTenant("_issuer");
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
