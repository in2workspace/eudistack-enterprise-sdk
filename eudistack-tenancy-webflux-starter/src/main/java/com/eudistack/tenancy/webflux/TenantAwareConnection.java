package com.eudistack.tenancy.webflux;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantSessionSql;
import com.eudistack.tenancy.TenantTransactions;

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
 * {@code SET LOCAL search_path}; without tenant, {@code SET LOCAL ROLE NONE} and
 * {@code SET LOCAL search_path TO public, pg_temp}. The tenant is read when the transaction begins, not when the
 * connection is taken from the pool. If the {@code SET LOCAL} fails, the transaction is rolled back, the physical
 * connection is closed so the pool discards it, the pooled connection is released and the error propagates.
 *
 * <p>A transaction keeps the tenant it began with: every statement and batch of the transaction checks, when it
 * executes, that the subscriber's context still has that tenant, and fails with {@link IllegalStateException} before
 * reaching the database if not. Outside a transaction nothing is checked or set: on a clean session the pool user
 * cannot read business tables, but session state left on the connection by a fault still applies.
 * Every other method goes to the delegate unchanged.
 */
final class TenantAwareConnection implements Connection, Wrapped<Connection> {

    private final Connection delegate;
    private final EudistackTenancyProperties tenancy;
    private final AtomicBoolean closed = new AtomicBoolean();

    /** The tenant the open transaction assumed ({@code ""} for none), or null outside a transaction. */
    private volatile String appliedTenant;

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
                    ? TenantSessionSql.withoutTenant()
                    : TenantSessionSql.forTenant(tenant, tenancy.schemaFor(tenant));
            return Flux.from(delegate.createStatement(sql).execute())
                    .flatMap(Result::getRowsUpdated)
                    .then(Mono.<Void>fromRunnable(() -> appliedTenant = tenant));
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
        return Mono.defer(() -> {
            appliedTenant = null;
            return closed.compareAndSet(false, true) ? Mono.from(delegate.close()) : Mono.empty();
        });
    }

    @Override
    public Publisher<Void> commitTransaction() {
        return Mono.from(delegate.commitTransaction()).doFinally(signal -> appliedTenant = null);
    }

    @Override
    public Batch createBatch() {
        return new GuardedBatch(delegate.createBatch());
    }

    /** Executes the publisher only if the context still has the tenant of the open transaction. */
    private <T> Flux<T> guarded(Publisher<T> execution) {
        return Flux.deferContextual(context -> {
            String applied = appliedTenant;
            String current = TenantReactiveContext.currentOrEmpty(context);
            if (applied != null && !applied.equals(current)) {
                return Flux.error(TenantTransactions.mismatch(applied, current));
            }
            return Flux.from(execution);
        });
    }

    @Override
    public Publisher<Void> createSavepoint(String name) {
        return delegate.createSavepoint(name);
    }

    @Override
    public Statement createStatement(String sql) {
        return new GuardedStatement(delegate.createStatement(sql));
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
        return Mono.from(delegate.rollbackTransaction()).doFinally(signal -> appliedTenant = null);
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

    /** A statement whose execution is checked against the tenant of the open transaction. */
    private final class GuardedStatement implements Statement, Wrapped<Statement> {

        private final Statement statement;

        GuardedStatement(Statement statement) {
            this.statement = statement;
        }

        @Override
        public Statement add() {
            statement.add();
            return this;
        }

        @Override
        public Statement bind(int index, Object value) {
            statement.bind(index, value);
            return this;
        }

        @Override
        public Statement bind(String name, Object value) {
            statement.bind(name, value);
            return this;
        }

        @Override
        public Statement bindNull(int index, Class<?> type) {
            statement.bindNull(index, type);
            return this;
        }

        @Override
        public Statement bindNull(String name, Class<?> type) {
            statement.bindNull(name, type);
            return this;
        }

        @Override
        public Statement returnGeneratedValues(String... columns) {
            statement.returnGeneratedValues(columns);
            return this;
        }

        @Override
        public Statement fetchSize(int rows) {
            statement.fetchSize(rows);
            return this;
        }

        @Override
        public Publisher<? extends Result> execute() {
            return guarded(Flux.defer(statement::execute));
        }

        @Override
        public Statement unwrap() {
            return statement;
        }
    }

    /** A batch whose execution is checked against the tenant of the open transaction. */
    private final class GuardedBatch implements Batch, Wrapped<Batch> {

        private final Batch batch;

        GuardedBatch(Batch batch) {
            this.batch = batch;
        }

        @Override
        public Batch add(String sql) {
            batch.add(sql);
            return this;
        }

        @Override
        public Publisher<? extends Result> execute() {
            return guarded(Flux.defer(batch::execute));
        }

        @Override
        public Batch unwrap() {
            return batch;
        }
    }
}
