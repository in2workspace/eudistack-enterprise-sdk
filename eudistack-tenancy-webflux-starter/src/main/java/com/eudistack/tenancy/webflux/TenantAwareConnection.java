package com.eudistack.tenancy.webflux;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantSessionSql;

import io.r2dbc.spi.Batch;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionMetadata;
import io.r2dbc.spi.IsolationLevel;
import io.r2dbc.spi.Result;
import io.r2dbc.spi.Statement;
import io.r2dbc.spi.TransactionDefinition;
import io.r2dbc.spi.ValidationDepth;
import io.r2dbc.spi.Wrapped;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * A pooled R2DBC connection whose transactions act as the tenant of the subscriber's Reactor Context.
 *
 * <p>{@code beginTransaction} runs {@code BEGIN} and then, in one round trip, {@code SET LOCAL ROLE} and
 * {@code SET LOCAL search_path}; without tenant only {@code SET LOCAL search_path TO public}. The tenant is read
 * when the transaction begins, not when the connection is taken from the pool. If the {@code SET LOCAL} fails, the
 * transaction is rolled back, the physical connection is closed so the pool discards it, the pooled connection is
 * released and the error propagates. Every other method goes to the delegate unchanged.
 */
final class TenantAwareConnection implements Connection, Wrapped<Connection> {

    private final Connection delegate;
    private final EudistackTenancyProperties tenancy;
    private final AtomicBoolean closed = new AtomicBoolean();

    private TenantAwareConnection(Connection delegate, EudistackTenancyProperties tenancy) {
        this.delegate = delegate;
        this.tenancy = tenancy;
    }

    static TenantAwareConnection wrap(Connection delegate, EudistackTenancyProperties tenancy) {
        return new TenantAwareConnection(delegate, tenancy);
    }

    @Override
    public Publisher<Void> beginTransaction() {
        return Mono.from(delegate.beginTransaction()).then(assumeTenant());
    }

    @Override
    public Publisher<Void> beginTransaction(TransactionDefinition definition) {
        return Mono.from(delegate.beginTransaction(definition)).then(assumeTenant());
    }

    private Mono<Void> assumeTenant() {
        return Mono.deferContextual(context -> {
            String tenant = TenantReactiveContext.currentOrEmpty(context);
            String sql = tenant.isEmpty()
                    ? TenantSessionSql.setPublicSearchPath()
                    : TenantSessionSql.forTenant(tenant, tenancy.schemaFor(tenant));
            return Flux.from(delegate.createStatement(sql).execute())
                    .flatMap(Result::getRowsUpdated)
                    .then();
        }).onErrorResume(error -> discard().then(Mono.error(error)));
    }

    /** Rolls back, closes the physical connection and releases the pooled one; every step is best effort. */
    private Mono<Void> discard() {
        return Mono.from(delegate.rollbackTransaction()).onErrorResume(e -> Mono.empty())
                .then(closePhysical())
                .then(Mono.from(close()).onErrorResume(e -> Mono.empty()));
    }

    private Mono<Void> closePhysical() {
        Connection physical = delegate;
        while (physical instanceof Wrapped<?> wrapped && wrapped.unwrap() instanceof Connection inner
                && inner != physical) {
            physical = inner;
        }
        if (physical == delegate) {
            return Mono.empty();
        }
        return Mono.from(physical.close()).onErrorResume(e -> Mono.empty());
    }

    /** Releases the delegate once; a second close, for example by the transaction manager, does nothing. */
    @Override
    public Publisher<Void> close() {
        return Mono.defer(() -> closed.compareAndSet(false, true) ? Mono.from(delegate.close()) : Mono.empty());
    }

    @Override
    public Publisher<Void> commitTransaction() {
        return delegate.commitTransaction();
    }

    @Override
    public Batch createBatch() {
        return delegate.createBatch();
    }

    @Override
    public Publisher<Void> createSavepoint(String name) {
        return delegate.createSavepoint(name);
    }

    @Override
    public Statement createStatement(String sql) {
        return delegate.createStatement(sql);
    }

    @Override
    public boolean isAutoCommit() {
        return delegate.isAutoCommit();
    }

    @Override
    public ConnectionMetadata getMetadata() {
        return delegate.getMetadata();
    }

    @Override
    public IsolationLevel getTransactionIsolationLevel() {
        return delegate.getTransactionIsolationLevel();
    }

    @Override
    public Publisher<Void> releaseSavepoint(String name) {
        return delegate.releaseSavepoint(name);
    }

    @Override
    public Publisher<Void> rollbackTransaction() {
        return delegate.rollbackTransaction();
    }

    @Override
    public Publisher<Void> rollbackTransactionToSavepoint(String name) {
        return delegate.rollbackTransactionToSavepoint(name);
    }

    @Override
    public Publisher<Void> setAutoCommit(boolean autoCommit) {
        return delegate.setAutoCommit(autoCommit);
    }

    @Override
    public Publisher<Void> setLockWaitTimeout(Duration timeout) {
        return delegate.setLockWaitTimeout(timeout);
    }

    @Override
    public Publisher<Void> setStatementTimeout(Duration timeout) {
        return delegate.setStatementTimeout(timeout);
    }

    @Override
    public Publisher<Void> setTransactionIsolationLevel(IsolationLevel isolationLevel) {
        return delegate.setTransactionIsolationLevel(isolationLevel);
    }

    @Override
    public Publisher<Boolean> validate(ValidationDepth depth) {
        return delegate.validate(depth);
    }

    @Override
    public Connection unwrap() {
        return delegate;
    }
}
