package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.testing.TenancyProperties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ServerHttpObservationFilter;

class TenantDomainFilterTest {

    private final AtomicInteger registryReads = new AtomicInteger();
    private final ActiveTenantRegistry registry = slug -> {
        registryReads.incrementAndGet();
        return Set.of("acme", "sandbox", "cgcom").contains(slug);
    };

    // EC-10
    @Test
    void doFilter_headerTenant_publishesForTheChainAndCleansUp() throws Exception {
        // Arrange
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", "acme");
        Seen seen = new Seen();

        // Act
        new TenantDomainFilter(multiTenant(), registry).doFilter(request, new MockHttpServletResponse(), seen.chain());

        // Assert
        assertThat(seen.context.get()).isEqualTo("acme");
        assertThat(seen.attribute.get()).isEqualTo("acme");
        assertThat(seen.mdc.get()).isEqualTo("acme");
        assertThat(TenantContext.current()).isEmpty();
        assertThat(MDC.get(TenantContextKeys.TENANT)).isNull();
    }

    // AC-12
    @Test
    void doFilter_serverObservation_carriesTheTenantForTheRootSpan() throws Exception {
        // Arrange
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", "acme");
        MockHttpServletResponse response = new MockHttpServletResponse();
        ServerRequestObservationContext observation = new ServerRequestObservationContext(request, response);
        request.setAttribute(ServerHttpObservationFilter.CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE, observation);

        // Act
        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, new MockFilterChain());

        // Assert
        assertThat((String) observation.get(TenantContextKeys.TENANT)).isEqualTo("acme");
    }

    // EC-10
    @Test
    void doFilter_noHeader_usesTheHostSubdomain() throws Exception {
        // Arrange
        MockHttpServletRequest request = request("/api/credentials");
        request.setServerName("sandbox.eudistack.net");
        Seen seen = new Seen();

        // Act
        new TenantDomainFilter(multiTenant(), registry).doFilter(request, new MockHttpServletResponse(), seen.chain());

        // Assert
        assertThat(seen.context.get()).isEqualTo("sandbox");
    }

    @Test
    void doFilter_previousMdcValue_restoresIt() throws Exception {
        // Arrange
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", "acme");
        MDC.put(TenantContextKeys.TENANT, "outer");

        // Act & Assert
        try {
            new TenantDomainFilter(multiTenant(), registry)
                    .doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

            assertThat(MDC.get(TenantContextKeys.TENANT)).isEqualTo("outer");
        } finally {
            MDC.remove(TenantContextKeys.TENANT);
        }
    }

    // EC-11
    @ParameterizedTest
    @ValueSource(strings = {"localhost", "eudistack.net", "10.0.0.1"})
    void doFilter_noTenantOnABusinessPath_returns400(String host) throws Exception {
        // Arrange
        MockHttpServletRequest request = request("/api/credentials");
        request.setServerName(host);
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();

        // Act
        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, seen.chain());

        // Assert
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString()).contains("\"status\":400");
        assertThat(seen.called.get()).isFalse();
        assertThat(registryReads).hasValue(0);
    }

    // EC-12
    @ParameterizedTest
    @ValueSource(strings = {"/health", "/health/readiness", "/info", "/prometheus", "/actuator/health",
        "/.well-known/openid-configuration"})
    void doFilter_excludedPath_continuesWithoutTenantNorRegistry(String path) throws Exception {
        // Arrange
        MockHttpServletRequest request = request(path);
        request.addHeader("X-Tenant", "does-not-exist");
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();

        // Act
        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, seen.chain());

        // Assert
        assertThat(seen.called.get()).isTrue();
        assertThat(seen.context.get()).isNull();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(registryReads).hasValue(0);
    }

    @Test
    void doFilter_customExcludePaths_replaceTheDefaults() throws Exception {
        // Arrange
        EudistackTenancyProperties tenancy = TenancyProperties.multiTenant("_verifier", true, List.of("/public/**"));
        MockHttpServletResponse publicResponse = new MockHttpServletResponse();
        MockHttpServletResponse healthResponse = new MockHttpServletResponse();

        new TenantDomainFilter(tenancy, registry).doFilter(request("/public/x"), publicResponse, new MockFilterChain());

        // Act
        new TenantDomainFilter(tenancy, registry).doFilter(request("/health"), healthResponse, new MockFilterChain());

        // Assert
        assertThat(publicResponse.getStatus()).isEqualTo(200);
        assertThat(healthResponse.getStatus()).isEqualTo(400);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/health/../api", "/health/%2e%2e/api", "/health;x=1", "//health"})
    void doFilter_pathThatOnlyLooksExcluded_isFiltered(String path) throws Exception {
        // Arrange
        MockHttpServletRequest request = request(path);
        MockHttpServletResponse response = new MockHttpServletResponse();

        // Act
        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, new MockFilterChain());

        // Assert
        assertThat(response.getStatus()).isEqualTo(400);
    }

    // ES-06
    @ParameterizedTest
    @ValueSource(strings = {"<script>alert(1)</script>", "acme\",\"status\":200", "1acme", "Acme"})
    void doFilter_malformedTenant_returns400WithoutEcho(String header) throws Exception {
        // Arrange
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", header);
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();

        // Act
        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, seen.chain());

        // Assert
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString()).contains("\"status\":400").doesNotContain(header);
        assertThat(seen.called.get()).isFalse();
        assertThat(registryReads).hasValue(0);
    }

    // ES-06
    @Test
    void doFilter_noHeaderAndMalformedSubdomain_returns400() throws Exception {
        // Arrange
        MockHttpServletRequest request = request("/api/credentials");
        request.setServerName("1acme.eudistack.net");
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();

        // Act
        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, seen.chain());

        // Assert
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(seen.called.get()).isFalse();
        assertThat(registryReads).hasValue(0);
    }

    // ES-07
    @Test
    void doFilter_unknownOrInactiveTenant_returns404WithoutEcho() throws Exception {
        // Arrange
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", "unknown-tenant");
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();

        // Act
        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, seen.chain());

        // Assert
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString()).contains("\"status\":404").doesNotContain("unknown-tenant");
        assertThat(seen.called.get()).isFalse();
    }

    @Test
    void doFilter_validateRegistryOff_publishesAWellFormedTenantWithoutTheRegistry() throws Exception {
        // Arrange
        EudistackTenancyProperties tenancy = TenancyProperties.multiTenant("_verifier", false, null);
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", "unknown-tenant");
        Seen seen = new Seen();

        // Act
        new TenantDomainFilter(tenancy, registry).doFilter(request, new MockHttpServletResponse(), seen.chain());

        // Assert
        assertThat(seen.context.get()).isEqualTo("unknown-tenant");
        assertThat(registryReads).hasValue(0);
    }

    @Test
    void doFilter_registryUnreadable_returns503() throws Exception {
        // Arrange
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", "acme");
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();
        ActiveTenantRegistry down = slug -> {
            throw new IllegalStateException("down");
        };

        // Act
        new TenantDomainFilter(multiTenant(), down).doFilter(request, response, seen.chain());

        // Assert
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString()).contains("\"status\":503");
        assertThat(seen.called.get()).isFalse();
    }

    @Test
    void doFilter_singleTenant_publishesTheFixedTenantAfterValidatingIt() throws Exception {
        // Arrange
        EudistackTenancyProperties tenancy = TenancyProperties.singleTenant("cgcom", "cgcom_adapter");
        MockHttpServletRequest request = request("/api/registrations");
        request.addHeader("X-Tenant", "acme");
        Seen seen = new Seen();

        // Act
        new TenantDomainFilter(tenancy, registry).doFilter(request, new MockHttpServletResponse(), seen.chain());

        // Assert
        assertThat(seen.context.get()).isEqualTo("cgcom");
        assertThat(registryReads).hasValue(1);
    }

    // EC-15
    @Test
    void doFilter_singleTenantNotActive_returns404() throws Exception {
        // Arrange
        EudistackTenancyProperties tenancy = TenancyProperties.singleTenant("dormant", "dormant_adapter");
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();

        // Act
        new TenantDomainFilter(tenancy, registry).doFilter(request("/api/registrations"), response, seen.chain());

        // Assert
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(seen.called.get()).isFalse();
    }

    private static MockHttpServletRequest request(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setServerName("localhost");
        return request;
    }

    private static EudistackTenancyProperties multiTenant() {
        return TenancyProperties.multiTenant("_verifier");
    }

    /** What the rest of the chain sees. */
    private static final class Seen {
        final AtomicReference<Boolean> called = new AtomicReference<>(false);
        final AtomicReference<String> context = new AtomicReference<>();
        final AtomicReference<Object> attribute = new AtomicReference<>();
        final AtomicReference<String> mdc = new AtomicReference<>();

        MockFilterChain chain() {
            return new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            }) {
                @Override
                public void doFilter(jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse response) {
                    called.set(true);
                    context.set(TenantContext.current().orElse(null));
                    attribute.set(request.getAttribute(TenantDomainFilter.TENANT_ATTRIBUTE));
                    mdc.set(MDC.get(TenantContextKeys.TENANT));
                }
            };
        }
    }
}
