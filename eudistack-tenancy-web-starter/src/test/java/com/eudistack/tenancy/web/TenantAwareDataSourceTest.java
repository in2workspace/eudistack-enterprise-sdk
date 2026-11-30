package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.logging.Logger;

import javax.sql.DataSource;

import com.eudistack.tenancy.EudistackTenancyProperties;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TenantAwareDataSourceTest {

    @Mock
    private DataSource delegate;
    @Mock
    private Connection physical;

    private TenantAwareDataSource dataSource;

    @BeforeEach
    void wrap() {
        dataSource = new TenantAwareDataSource(delegate, tenancy());
    }

    // ES-05
    @Test
    void getConnection_otherCredentials_throwsUnsupportedOperation() {
        // Act & Assert
        assertThatThrownBy(() -> dataSource.getConnection("someone", "else"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void unwrap_selfOrPoolType_returnsMatchingObject() throws SQLException {
        // Arrange
        when(delegate.isWrapperFor(StringBuilder.class)).thenReturn(true);
        when(delegate.unwrap(StringBuilder.class)).thenReturn(new StringBuilder("pool"));

        // Act & Assert
        assertThat(dataSource.unwrap(TenantAwareDataSource.class)).isSameAs(dataSource);
        assertThat(dataSource.isWrapperFor(TenantAwareDataSource.class)).isTrue();
        assertThat(dataSource.isWrapperFor(StringBuilder.class)).isTrue();
        assertThat(dataSource.unwrap(StringBuilder.class)).hasToString("pool");
        assertThat(dataSource.getDelegate()).isSameAs(delegate);
    }

    @Test
    void otherMethods_any_delegateToThePool() throws Exception {
        // Arrange
        PrintWriter writer = new PrintWriter(new StringWriter());
        when(delegate.getLogWriter()).thenReturn(writer);
        when(delegate.getLoginTimeout()).thenReturn(7);
        when(delegate.getParentLogger()).thenReturn(Logger.getGlobal());

        // Act
        dataSource.setLogWriter(writer);
        dataSource.setLoginTimeout(7);

        // Assert
        verify(delegate).setLogWriter(writer);
        verify(delegate).setLoginTimeout(7);
        assertThat(dataSource.getLogWriter()).isSameAs(writer);
        assertThat(dataSource.getLoginTimeout()).isEqualTo(7);
        assertThat(dataSource.getParentLogger()).isSameAs(Logger.getGlobal());
    }

    @Test
    void getConnection_proxy_unwrapsAndDelegates() throws SQLException {
        // Arrange
        when(delegate.getConnection()).thenReturn(physical);
        when(physical.isWrapperFor(StringBuilder.class)).thenReturn(false);
        when(physical.getSchema()).thenReturn("public");

        // Act
        Connection connection = dataSource.getConnection();

        // Assert
        assertThat(connection.unwrap(Connection.class)).isSameAs(connection);
        assertThat(connection.isWrapperFor(Connection.class)).isTrue();
        assertThat(connection.isWrapperFor(StringBuilder.class)).isFalse();
        assertThat(connection.getSchema()).isEqualTo("public");
        assertThat(connection).isEqualTo(connection).isNotEqualTo(physical);
        assertThat(connection.hashCode()).isEqualTo(System.identityHashCode(connection));
        assertThat(connection.toString()).startsWith("TenantConnection[");
    }

    @Test
    void getConnection_poolThrows_throwsTheOriginalException() throws SQLException {
        // Arrange
        when(delegate.getConnection()).thenReturn(physical);
        SQLException failure = new SQLException("gone", "08003");
        when(physical.getSchema()).thenThrow(failure);

        Connection connection = dataSource.getConnection();

        // Act & Assert
        assertThatThrownBy(connection::getSchema).isSameAs(failure);
    }

    // EC-05
    @Test
    void runWithTenant_invalidSlug_throwsAndLeavesNoTenant() {
        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> TenantContext.runWithTenant("ACME", () -> {
        }));
        assertThat(TenantContext.current()).isEmpty();
    }

    private static EudistackTenancyProperties tenancy() {
        EudistackTenancyProperties tenancy = new EudistackTenancyProperties();
        tenancy.setSchemaSuffix("_web");
        return tenancy;
    }
}
