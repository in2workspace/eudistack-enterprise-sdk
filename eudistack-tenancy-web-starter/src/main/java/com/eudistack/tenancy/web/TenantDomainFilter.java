package com.eudistack.tenancy.web;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.TenantRequestSupport;
import com.eudistack.tenancy.TenantResolution;
import com.eudistack.tenancy.TenantResolver;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.filter.ServerHttpObservationFilter;

/**
 * Resolves the tenant of a request once, with {@link TenantResolver}, and publishes it for the rest of the chain: in
 * {@link TenantContext}, in the MDC, in the request attribute {@link #TENANT_ATTRIBUTE} and in the context of the server
 * observation, all under {@code tenantDomain}. A missing or malformed tenant is answered with 400, an unknown or inactive one with 404, and
 * an unreadable registry with 503, always with a fixed problem document. Paths of
 * {@code eudistack.tenancy.exclude-paths} are not filtered.
 */
public class TenantDomainFilter extends OncePerRequestFilter {

    /** The request attribute with the tenant slug; the same key the verifier and its audit resolver already read. */
    public static final String TENANT_ATTRIBUTE = TenantContextKeys.TENANT;

    private static final Logger LOG = LoggerFactory.getLogger(TenantDomainFilter.class);

    private final EudistackTenancyProperties tenancy;
    private final TenantResolver resolver;

    public TenantDomainFilter(EudistackTenancyProperties tenancy, ActiveTenantRegistry registry) {
        this.tenancy = tenancy;
        this.resolver = new TenantResolver(registry::isActive);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return TenantRequestSupport.isExcluded(path, tenancy.excludePaths());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        TenantResolution resolution;
        try {
            resolution = resolver.resolve(tenancy, request.getHeader(TenantRequestSupport.HEADER),
                    request.getServerName());
        } catch (RuntimeException e) {
            LOG.error("The tenant registry cannot be read", e);
            problem(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, TenantRequestSupport.UNAVAILABLE_BODY);
            return;
        }
        switch (resolution.status()) {
            case TenantResolution.OK -> withTenant(resolution.slug(), request, response, chain);
            case TenantResolution.NOT_FOUND ->
                    problem(response, HttpServletResponse.SC_NOT_FOUND, TenantRequestSupport.NOT_FOUND_BODY);
            default -> problem(response, HttpServletResponse.SC_BAD_REQUEST, TenantRequestSupport.BAD_REQUEST_BODY);
        }
    }

    private static void withTenant(String tenant, HttpServletRequest request, HttpServletResponse response,
                                   FilterChain chain) throws ServletException, IOException {
        request.setAttribute(TENANT_ATTRIBUTE, tenant);
        // The root span and http.server.requests are tagged from here: the observation ends after the chain.
        ServerHttpObservationFilter.findObservationContext(request)
                .ifPresent(observation -> observation.put(TenantContextKeys.TENANT, tenant));
        String previous = MDC.get(TenantContextKeys.TENANT);
        MDC.put(TenantContextKeys.TENANT, tenant);
        try {
            ScopedValue.where(TenantContext.CURRENT, tenant).call(() -> {
                chain.doFilter(request, response);
                return null;
            });
        } catch (ServletException | IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new ServletException(e);
        } finally {
            if (previous == null) {
                MDC.remove(TenantContextKeys.TENANT);
            } else {
                MDC.put(TenantContextKeys.TENANT, previous);
            }
        }
    }

    private static void problem(HttpServletResponse response, int status, String body) throws IOException {
        response.setStatus(status);
        response.setContentType(TenantRequestSupport.PROBLEM_CONTENT_TYPE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(body);
    }
}
