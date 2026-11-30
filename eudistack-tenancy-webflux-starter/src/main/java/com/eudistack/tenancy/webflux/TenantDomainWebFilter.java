package com.eudistack.tenancy.webflux;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.TenantRequestSupport;
import com.eudistack.tenancy.TenantResolution;
import com.eudistack.tenancy.TenantSlug;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Resolves the tenant of a request once and writes it in the Reactor Context under {@link TenantContextKeys#TENANT}
 * for the rest of the chain, and in the exchange attribute of the same name. The MDC follows the Reactor Context
 * through the {@code tenantDomain} accessor that the auto-configuration registers. How the tenant is read is
 * {@link TenantResolution} (EUD-378, assumption S-2). Operational endpoints are not filtered.
 */
public class TenantDomainWebFilter implements WebFilter, Ordered {

    private static final Logger LOG = LoggerFactory.getLogger(TenantDomainWebFilter.class);

    private final EudistackTenancyProperties tenancy;
    private final ReactiveActiveTenantRegistry registry;
    private final int order;

    public TenantDomainWebFilter(EudistackTenancyProperties tenancy, ReactiveActiveTenantRegistry registry, int order) {
        this.tenancy = tenancy;
        this.registry = registry;
        this.order = order;
    }

    @Override
    public int getOrder() {
        return order;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (TenantRequestSupport.isOperationalPath(request.getPath().pathWithinApplication().value())) {
            return chain.filter(exchange);
        }
        String header = request.getHeaders().getFirst(TenantRequestSupport.HEADER);
        String host = request.getURI().getHost();

        return activeTenants(header, host)
                .map(active -> Optional.of(TenantResolution.resolve(tenancy, header, host, active)))
                .onErrorResume(error -> {
                    LOG.error("The tenant registry cannot be read", error);
                    return Mono.just(Optional.empty());
                })
                .flatMap(resolution -> resolution
                        .map(found -> apply(found, exchange, chain))
                        .orElseGet(() -> problem(exchange.getResponse(), HttpStatus.SERVICE_UNAVAILABLE,
                                TenantRequestSupport.UNAVAILABLE_BODY)));
    }

    /** The registry is read only when there is a candidate tenant to validate. */
    private Mono<Predicate<String>> activeTenants(String header, String host) {
        boolean candidate = !tenancy.isSingleTenant()
                && (TenantRequestSupport.normalise(header).isPresent()
                || TenantRequestSupport.hostLabel(host).filter(TenantSlug::isValid).isPresent());
        if (!candidate) {
            return Mono.just(slug -> false);
        }
        return registry.activeTenants().map(slugs -> (Set<String>) slugs).map(slugs -> slugs::contains);
    }

    private Mono<Void> apply(TenantResolution resolution, ServerWebExchange exchange, WebFilterChain chain) {
        return switch (resolution.kind()) {
            case NOT_FOUND -> problem(exchange.getResponse(), HttpStatus.NOT_FOUND, TenantRequestSupport.NOT_FOUND_BODY);
            case NONE -> chain.filter(exchange);
            case TENANT -> {
                String tenant = resolution.tenant();
                exchange.getAttributes().put(TenantContextKeys.TENANT, tenant);
                yield chain.filter(exchange).contextWrite(context -> context.put(TenantContextKeys.TENANT, tenant));
            }
        };
    }

    private static Mono<Void> problem(ServerHttpResponse response, HttpStatus status, String body) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.parseMediaType(TenantRequestSupport.PROBLEM_CONTENT_TYPE));
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }
}
