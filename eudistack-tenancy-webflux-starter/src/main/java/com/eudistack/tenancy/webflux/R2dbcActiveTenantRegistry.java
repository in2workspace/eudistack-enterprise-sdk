package com.eudistack.tenancy.webflux;

import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;

import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Reads the active tenants of {@code public.tenant_registry} outside any transaction, as the pool user (which may read
 * the registry without a tenant role), and keeps them for a minute. A failed read is not kept.
 */
public class R2dbcActiveTenantRegistry implements ReactiveActiveTenantRegistry {

    static final Duration TTL = Duration.ofSeconds(60);
    private static final String ACTIVE_TENANTS = "SELECT schema_name FROM public.tenant_registry WHERE status = 'active'";

    private final Mono<Set<String>> active;

    public R2dbcActiveTenantRegistry(ConnectionFactory connectionFactory) {
        this.active = Mono.usingWhen(
                        Mono.defer(() -> Mono.from(connectionFactory.create())),
                        R2dbcActiveTenantRegistry::read,
                        Connection::close)
                .cache(slugs -> TTL, error -> Duration.ZERO, () -> TTL);
    }

    @Override
    public Mono<Set<String>> activeTenants() {
        return active;
    }

    private static Mono<Set<String>> read(Connection connection) {
        return Flux.from(connection.createStatement(ACTIVE_TENANTS).execute())
                .flatMap(result -> result.map((row, metadata) -> row.get(0, String.class)))
                .collect(Collectors.toUnmodifiableSet());
    }
}
