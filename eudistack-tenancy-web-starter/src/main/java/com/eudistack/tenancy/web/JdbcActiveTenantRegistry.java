package com.eudistack.tenancy.web;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

import javax.sql.DataSource;

/**
 * Reads the active tenants of {@code public.tenant_registry} in autocommit, as the pool user (which may read the
 * registry without a tenant role), and keeps them for a minute.
 */
public class JdbcActiveTenantRegistry implements ActiveTenantRegistry {

    static final Duration TTL = Duration.ofSeconds(60);
    private static final String ACTIVE_TENANTS = "SELECT schema_name FROM public.tenant_registry WHERE status = 'active'";

    private final DataSource dataSource;
    private final Clock clock;
    private volatile Snapshot snapshot;

    public JdbcActiveTenantRegistry(DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    JdbcActiveTenantRegistry(DataSource dataSource, Clock clock) {
        this.dataSource = dataSource;
        this.clock = clock;
    }

    @Override
    public boolean isActive(String slug) {
        Snapshot current = snapshot;
        Instant now = clock.instant();
        if (current == null || now.isAfter(current.expiresAt())) {
            current = new Snapshot(load(), now.plus(TTL));
            snapshot = current;
        }
        return current.slugs().contains(slug);
    }

    private Set<String> load() {
        Set<String> slugs = new HashSet<>();
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(ACTIVE_TENANTS)) {
            while (result.next()) {
                slugs.add(result.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The tenant registry cannot be read", e);
        }
        return Set.copyOf(slugs);
    }

    private record Snapshot(Set<String> slugs, Instant expiresAt) {
    }
}
