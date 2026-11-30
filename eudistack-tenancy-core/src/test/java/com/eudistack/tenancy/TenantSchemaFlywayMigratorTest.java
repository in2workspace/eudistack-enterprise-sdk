package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.autoconfigure.flyway.FlywayProperties;
import org.springframework.core.Ordered;

class TenantSchemaFlywayMigratorTest {

    // ES-04
    @ParameterizedTest
    @ValueSource(strings = {"url", "user", "password"})
    void run_flywayCredentialMissing_throwsIllegalState(String missing) {
        // Arrange
        FlywayProperties flyway = new FlywayProperties();
        flyway.setUrl("url".equals(missing) ? null : "jdbc:postgresql://localhost/db");
        flyway.setUser("user".equals(missing) ? " " : "eudistack_flyway_user");
        flyway.setPassword("password".equals(missing) ? null : "secret");
        TenantSchemaFlywayMigrator migrator =
                new TenantSchemaFlywayMigrator(flyway, EudistackTenancyPropertiesTest.multiTenant("_issuer"));

        // Act & Assert
        assertThatIllegalStateException()
                .isThrownBy(() -> migrator.run(new DefaultApplicationArguments()))
                .withMessageContaining("spring.flyway." + missing);
    }

    @Test
    void getOrder_always_returnsHighestPrecedence() {
        // Act
        TenantSchemaFlywayMigrator migrator = new TenantSchemaFlywayMigrator(new FlywayProperties(),
                EudistackTenancyPropertiesTest.multiTenant("_issuer"));

        // Assert
        org.assertj.core.api.Assertions.assertThat(migrator.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
    }

    // ES-03: a rejected grant is not swallowed, whatever its SQLSTATE
    @Test
    void grantSchemaPrivileges_grantRejected_propagatesTheSqlException() throws SQLException {
        // Arrange
        Connection connection = mock(Connection.class);
        PreparedStatement check = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);
        Statement statement = mock(Statement.class);
        when(connection.prepareStatement(anyString())).thenReturn(check);
        when(check.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getBoolean(1)).thenReturn(true);
        when(result.getBoolean(2)).thenReturn(true);
        when(connection.createStatement()).thenReturn(statement);
        SQLException undefinedObject = new SQLException("role does not exist", "42704");
        when(statement.execute(startsWith("GRANT USAGE ON SCHEMA"))).thenThrow(undefinedObject);

        // Act & Assert
        assertThatThrownBy(() -> TenantSchemaFlywayMigrator.grantSchemaPrivileges(connection, "a", "a_issuer"))
                .isSameAs(undefinedObject);
    }
}
