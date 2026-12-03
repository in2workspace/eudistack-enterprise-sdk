package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class JdbcActiveTenantRegistryTest {

    @Mock
    private DataSource dataSource;
    @Mock
    private Connection connection;
    @Mock
    private Statement statement;
    @Mock
    private ResultSet result;

    @Test
    void isActive_withinSixtySeconds_readsTheRegistryOnce() throws SQLException {
        // Arrange
        stubRegistryWith("acme");
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-27T10:00:00Z"));

        // Act
        JdbcActiveTenantRegistry registry = new JdbcActiveTenantRegistry(dataSource, clock(now));

        // Assert
        assertThat(registry.isActive("acme")).isTrue();
        assertThat(registry.isActive("other")).isFalse();
        now.set(now.get().plus(Duration.ofSeconds(59)));
        assertThat(registry.isActive("acme")).isTrue();
        verify(dataSource, times(1)).getConnection();

        now.set(now.get().plus(Duration.ofSeconds(2)));
        assertThat(registry.isActive("acme")).isTrue();
        verify(dataSource, times(2)).getConnection();
    }

    @Test
    void isActive_registryUnreadable_throwsIllegalState() throws SQLException {
        // Arrange
        when(dataSource.getConnection()).thenThrow(new SQLException("down", "08001"));

        // Act & Assert
        assertThatIllegalStateException()
                .isThrownBy(() -> new JdbcActiveTenantRegistry(dataSource).isActive("acme"));
    }

    private void stubRegistryWith(String slug) throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(result);
        when(result.next()).thenReturn(true, false, true, false);
        when(result.getString(1)).thenReturn(slug);
    }

    private static Clock clock(AtomicReference<Instant> now) {
        return new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
    }
}
