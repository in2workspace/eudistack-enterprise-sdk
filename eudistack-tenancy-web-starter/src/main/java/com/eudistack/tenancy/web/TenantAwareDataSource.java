package com.eudistack.tenancy.web;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.logging.Logger;

import javax.sql.DataSource;

import com.eudistack.tenancy.EudistackTenancyProperties;

/**
 * Wraps the pool so that every transaction acts as the tenant of {@link TenantContext}: on the first statement after
 * {@code setAutoCommit(false)} the connection runs {@code SET LOCAL ROLE} and {@code SET LOCAL search_path}. Both end
 * with the transaction, so the connection goes back to the pool as the pool user. Taking a connection from the pool
 * does not touch the session, and a statement in autocommit runs no {@code SET LOCAL}: on a clean session it runs as
 * the pool user and cannot read business tables. A session-level {@code SET ROLE} or {@code SET search_path} left on
 * the connection by a fault would still apply to it; only a transaction overrides that state.
 */
public final class TenantAwareDataSource implements DataSource {

    private final DataSource delegate;
    private final EudistackTenancyProperties tenancy;

    public TenantAwareDataSource(DataSource delegate, EudistackTenancyProperties tenancy) {
        this.delegate = delegate;
        this.tenancy = tenancy;
    }

    /** The wrapped pool. */
    public DataSource getDelegate() {
        return delegate;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return TenantConnection.wrap(delegate.getConnection(), tenancy);
    }

    /** Not supported: the pool has a single login user. */
    @Override
    public Connection getConnection(String username, String password) {
        throw new UnsupportedOperationException("The tenant-aware pool has a single login user");
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return delegate.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        delegate.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        delegate.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return delegate.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return delegate.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        return delegate.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || delegate.isWrapperFor(iface);
    }
}
