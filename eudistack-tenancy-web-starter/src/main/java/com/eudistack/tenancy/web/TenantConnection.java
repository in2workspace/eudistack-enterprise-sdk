package com.eudistack.tenancy.web;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;
import java.util.Set;

import com.eudistack.tenancy.EudistackTenancyProperties;
import com.eudistack.tenancy.TenantSessionSql;
import com.eudistack.tenancy.TenantTransactions;

/**
 * A pooled connection that assumes the tenant role inside each transaction.
 *
 * <p>{@code createStatement}, {@code prepareStatement} and {@code prepareCall}: if autocommit is off and this
 * transaction has not assumed the role yet, run {@code SET LOCAL ROLE} and {@code SET LOCAL search_path} on the
 * delegate first. Without tenant, {@code SET LOCAL ROLE NONE} and {@code SET LOCAL search_path TO public, pg_temp}
 * (EUD-378, assumption S-3).
 * {@code commit}, {@code rollback}, a change of autocommit and {@code close} end the transaction and forget it.
 *
 * <p>A transaction keeps the tenant it began with. If a later statement of the same transaction runs with another
 * tenant in {@link TenantContext}, or with none, it fails with {@link IllegalStateException} before reaching the
 * database: a transaction opened outside {@code runWithTenant} cannot carry the work of several tenants.
 *
 * <p>If a {@code SET LOCAL} fails, the transaction is rolled back and the physical connection is aborted, so the pool
 * discards it instead of lending it again.
 *
 * <p>It is a dynamic proxy of {@link Connection}: every other method goes to the delegate unchanged.
 */
final class TenantConnection implements InvocationHandler {

    private static final Set<String> STATEMENT_FACTORIES = Set.of("createStatement", "prepareStatement", "prepareCall");

    private final Connection delegate;
    private final EudistackTenancyProperties tenancy;
    /** The tenant this transaction assumed; empty for a transaction without tenant; null if none assumed yet. */
    private Optional<String> appliedTenant;

    private TenantConnection(Connection delegate, EudistackTenancyProperties tenancy) {
        this.delegate = delegate;
        this.tenancy = tenancy;
    }

    static Connection wrap(Connection delegate, EudistackTenancyProperties tenancy) {
        return (Connection) Proxy.newProxyInstance(TenantConnection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, new TenantConnection(delegate, tenancy));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        int arity = args == null ? 0 : args.length;
        switch (name) {
            case "equals":
                return proxy == args[0];
            case "hashCode":
                return System.identityHashCode(proxy);
            case "toString":
                return "TenantConnection[" + delegate + "]";
            case "unwrap":
                return ((Class<?>) args[0]).isInstance(proxy) ? proxy : delegate.unwrap((Class<?>) args[0]);
            case "isWrapperFor":
                return ((Class<?>) args[0]).isInstance(proxy) || delegate.isWrapperFor((Class<?>) args[0]);
            case "setAutoCommit":
                boolean before = delegate.getAutoCommit();
                Object result = forward(method, args);
                if (before != (Boolean) args[0]) {
                    appliedTenant = null;
                }
                return result;
            case "commit", "close":
                appliedTenant = null;
                return forward(method, args);
            case "rollback":
                if (arity == 0) {
                    appliedTenant = null;
                }
                return forward(method, args);
            default:
                if (STATEMENT_FACTORIES.contains(name)) {
                    applyTenant();
                }
                return forward(method, args);
        }
    }

    private void applyTenant() throws SQLException {
        if (delegate.getAutoCommit()) {
            return;
        }
        Optional<String> tenant = TenantContext.current();
        if (appliedTenant != null) {
            TenantTransactions.requireSameTenant(appliedTenant.orElse(TenantTransactions.NO_TENANT),
                    tenant.orElse(TenantTransactions.NO_TENANT));
            return;
        }
        try (Statement statement = delegate.createStatement()) {
            if (tenant.isPresent()) {
                statement.execute(TenantSessionSql.forTenant(tenant.get(), tenancy.schemaFor(tenant.get())));
            } else {
                statement.execute(TenantSessionSql.withoutTenant());
            }
            appliedTenant = tenant;
        } catch (SQLException e) {
            discard(e);
            throw e;
        }
    }

    /** Rolls back and aborts the physical connection; the pool evicts it when it comes back. */
    private void discard(SQLException cause) {
        try {
            delegate.rollback();
        } catch (SQLException rollbackFailure) {
            cause.addSuppressed(rollbackFailure);
        }
        try {
            delegate.abort(Runnable::run);
        } catch (SQLException abortFailure) {
            cause.addSuppressed(abortFailure);
        }
    }

    private Object forward(Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
