package com.eudistack.tenancy.webflux;

import com.eudistack.tenancy.EudistackTenancyProperties;

import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryMetadata;
import io.r2dbc.spi.Wrapped;
import org.reactivestreams.Publisher;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;

/**
 * Wraps the pool so that every transaction acts as the tenant of the Reactor Context: at the end of
 * {@code beginTransaction} the connection runs {@code SET LOCAL ROLE} and {@code SET LOCAL search_path}. Both end with
 * the transaction. {@code create()} does not touch the session, and a statement outside a transaction runs no
 * {@code SET LOCAL}: on a clean session it runs as the pool user and cannot read business tables. A session-level
 * {@code SET ROLE} or {@code SET search_path} left on the connection by a fault would still apply to it; only a
 * transaction overrides that state.
 */
public final class TenantAwareConnectionFactory implements ConnectionFactory, Wrapped<ConnectionFactory>,
        AutoCloseable {

    private final ConnectionFactory delegate;
    private final EudistackTenancyProperties tenancy;

    public TenantAwareConnectionFactory(ConnectionFactory delegate, EudistackTenancyProperties tenancy) {
        this.delegate = delegate;
        this.tenancy = tenancy;
    }

    @Override
    public Publisher<? extends Connection> create() {
        return Mono.from(delegate.create()).map(connection -> TenantAwareConnection.wrap(connection, tenancy));
    }

    @Override
    public ConnectionFactoryMetadata getMetadata() {
        return delegate.getMetadata();
    }

    @Override
    public ConnectionFactory unwrap() {
        return delegate;
    }

    /** Disposes the wrapped pool, so that the application context still closes it on shutdown. */
    @Override
    public void close() {
        if (delegate instanceof Disposable disposable) {
            disposable.dispose();
        }
    }
}
