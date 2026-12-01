package com.eudistack.tenancy.webflux;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantContextKeys;
import com.eudistack.tenancy.TenantRequestSupport;
import com.eudistack.tenancy.TenantResolution;
import com.eudistack.tenancy.TenantResolver;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Resolves the tenant of a request once, with {@link TenantResolver}, and writes it in the Reactor Context under
 * {@link TenantContextKeys#TENANT} for the rest of the chain, in the exchange attribute of the same name and in the
 * context of the server observation, from which the observability starter tags the root span. The MDC
 * follows the Reactor Context through the {@code tenantDomain} accessor that the auto-configuration registers. A
 * missing or malformed tenant is answered with 400, an unknown or inactive one with 404, and an unreadable registry
 * with 503, always with a fixed problem document. Paths of {@code eudistack.tenancy.exclude-paths} are not filtered.
 */
public class TenantDomainWebFilter implements WebFilter, Ordered {

    /** Order of the filter (design 1.3, §5.2): before Spring Security ({@code -100}). */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    private static final Logger LOG = LoggerFactory.getLogger(TenantDomainWebFilter.class);

    /** The rule without the registry: it decides 400 before the registry is read. */
    private static final TenantResolver FORMAT_ONLY = new TenantResolver(slug -> true);

    private final EudistackTenancyProperties tenancy;
    private final ReactiveActiveTenantRegistry registry;

    public TenantDomainWebFilter(EudistackTenancyProperties tenancy, ReactiveActiveTenantRegistry registry) {
        this.tenancy = tenancy;
        this.registry = registry;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (TenantRequestSupport.isExcluded(request.getPath().pathWithinApplication().value(),
                tenancy.excludePaths())) {
            return chain.filter(exchange);
        }
        String header = request.getHeaders().getFirst(TenantRequestSupport.HEADER);
        String host = request.getURI().getHost();

        // The same rule as the Servlet filter: a missing or malformed tenant is a 400 whatever the registry says,
        // and the registry, read reactively, only validates a well-formed slug.
        TenantResolution format = FORMAT_ONLY.resolve(tenancy, header, host);
        if (!format.isResolved() || !tenancy.validateRegistry()) {
            return apply(format, exchange, chain);
        }
        return registry.activeTenants()
                .map(active -> Optional.of(new TenantResolver(active::contains).resolve(tenancy, header, host)))
                .onErrorResume(error -> {
                    LOG.error("The tenant registry cannot be read", error);
                    return Mono.just(Optional.empty());
                })
                .flatMap(resolution -> resolution
                        .map(found -> apply(found, exchange, chain))
                        .orElseGet(() -> problem(exchange.getResponse(), HttpStatus.SERVICE_UNAVAILABLE,
                                TenantRequestSupport.UNAVAILABLE_BODY)));
    }

    private Mono<Void> apply(TenantResolution resolution, ServerWebExchange exchange, WebFilterChain chain) {
        return switch (resolution.status()) {
            case TenantResolution.OK -> {
                String tenant = resolution.slug();
                exchange.getAttributes().put(TenantContextKeys.TENANT, tenant);
                // The root span and http.server.requests are tagged from here: the observation ends after the chain.
                ServerRequestObservationContext.findCurrent(exchange.getAttributes())
                        .ifPresent(observation -> observation.put(TenantContextKeys.TENANT, tenant));
                yield chain.filter(exchange).contextWrite(context -> context.put(TenantContextKeys.TENANT, tenant));
            }
            case TenantResolution.NOT_FOUND ->
                    problem(exchange.getResponse(), HttpStatus.NOT_FOUND, TenantRequestSupport.NOT_FOUND_BODY);
            default -> problem(exchange.getResponse(), HttpStatus.BAD_REQUEST, TenantRequestSupport.BAD_REQUEST_BODY);
        };
    }

    private static Mono<Void> problem(ServerHttpResponse response, HttpStatus status, String body) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.parseMediaType(TenantRequestSupport.PROBLEM_CONTENT_TYPE));
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }
}
