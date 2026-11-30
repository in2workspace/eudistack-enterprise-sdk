package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantContextKeys;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TenantDomainFilterTest {

    private final AtomicInteger registryReads = new AtomicInteger();
    private final ActiveTenantRegistry registry = slug -> {
        registryReads.incrementAndGet();
        return Set.of("acme", "sandbox").contains(slug);
    };

    // EC-10
    @Test
    void doFilter_headerTenant_publishesForTheChainAndCleansUp() throws Exception {
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", "acme");
        Seen seen = new Seen();

        new TenantDomainFilter(multiTenant(), registry).doFilter(request, new MockHttpServletResponse(), seen.chain());

        assertThat(seen.context.get()).isEqualTo("acme");
        assertThat(seen.attribute.get()).isEqualTo("acme");
        assertThat(seen.mdc.get()).isEqualTo("acme");
        assertThat(TenantContext.current()).isEmpty();
        assertThat(MDC.get(TenantContextKeys.TENANT)).isNull();
    }

    // EC-10
    @Test
    void doFilter_noHeader_usesTheHost() throws Exception {
        MockHttpServletRequest request = request("/api/credentials");
        request.setServerName("sandbox.eudistack.net");
        Seen seen = new Seen();

        new TenantDomainFilter(multiTenant(), registry).doFilter(request, new MockHttpServletResponse(), seen.chain());

        assertThat(seen.context.get()).isEqualTo("sandbox");
    }

    @Test
    void doFilter_previousMdcValue_restoresIt() throws Exception {
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", "acme");
        MDC.put(TenantContextKeys.TENANT, "outer");
        try {
            new TenantDomainFilter(multiTenant(), registry)
                    .doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

            assertThat(MDC.get(TenantContextKeys.TENANT)).isEqualTo("outer");
        } finally {
            MDC.remove(TenantContextKeys.TENANT);
        }
    }

    // EC-11
    @Test
    void doFilter_noTenant_continuesWithoutTenant() throws Exception {
        MockHttpServletRequest request = request("/api/credentials");
        request.setServerName("localhost");
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();

        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, seen.chain());

        assertThat(seen.called.get()).isTrue();
        assertThat(seen.context.get()).isNull();
        assertThat(seen.attribute.get()).isNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    // EC-12
    @ParameterizedTest
    @ValueSource(strings = {"/health", "/health/readiness", "/info", "/prometheus"})
    void doFilter_operationalPath_continuesWithoutRegistry(String path) throws Exception {
        MockHttpServletRequest request = request(path);
        request.addHeader("X-Tenant", "does-not-exist");
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();

        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, seen.chain());

        assertThat(seen.called.get()).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(registryReads).hasValue(0);
    }

    @Test
    void doFilter_pathThatOnlyLooksOperational_isFiltered() throws Exception {
        MockHttpServletRequest request = request("/health/../api");
        request.addHeader("X-Tenant", "does-not-exist");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(404);
    }

    // ES-06
    @ParameterizedTest
    @ValueSource(strings = {"unknown", "<script>alert(1)</script>", "acme\",\"status\":200"})
    void doFilter_malformedOrInactiveTenant_returns404WithoutEcho(String header) throws Exception {
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", header);
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();

        new TenantDomainFilter(multiTenant(), registry).doFilter(request, response, seen.chain());

        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString()).contains("\"status\":404").doesNotContain(header);
        assertThat(seen.called.get()).isFalse();
    }

    @Test
    void doFilter_registryUnreadable_returns503() throws Exception {
        MockHttpServletRequest request = request("/api/credentials");
        request.addHeader("X-Tenant", "acme");
        Seen seen = new Seen();
        MockHttpServletResponse response = new MockHttpServletResponse();
        ActiveTenantRegistry down = slug -> {
            throw new IllegalStateException("down");
        };

        new TenantDomainFilter(multiTenant(), down).doFilter(request, response, seen.chain());

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("\"status\":503");
        assertThat(seen.called.get()).isFalse();
    }

    @Test
    void doFilter_singleTenant_publishesFixedTenant() throws Exception {
        EudistackTenancyProperties tenancy = new EudistackTenancyProperties();
        tenancy.setFixedTenant("cgcom");
        tenancy.setSchemaOverride("cgcom_adapter");
        MockHttpServletRequest request = request("/api/registrations");
        request.addHeader("X-Tenant", "acme");
        Seen seen = new Seen();

        new TenantDomainFilter(tenancy, registry).doFilter(request, new MockHttpServletResponse(), seen.chain());

        assertThat(seen.context.get()).isEqualTo("cgcom");
        assertThat(registryReads).hasValue(0);
    }

    private static MockHttpServletRequest request(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setServerName("localhost");
        return request;
    }

    private static EudistackTenancyProperties multiTenant() {
        EudistackTenancyProperties tenancy = new EudistackTenancyProperties();
        tenancy.setSchemaSuffix("_verifier");
        return tenancy;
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
