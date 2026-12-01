package com.eudistack.tenancy.web;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * The JDBC defaults of the Servlet starter (design AD-4 and AD-7), at the lowest precedence so a value of the service
 * wins (ac.md EC-02). Every connection of the business pool starts with {@code logServerErrorDetail=false}, so the
 * {@code Detail} of a PostgreSQL error, which can hold the values of the row, never reaches the exception message
 * nor the span. datasource-micrometer observes only queries.
 */
public class WebObservabilityEnvironmentPostProcessor implements EnvironmentPostProcessor {

    /** The name of the property source with the defaults. */
    public static final String PROPERTY_SOURCE = "eudistackWebObservabilityDefaults";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.getPropertySources().contains(PROPERTY_SOURCE)) {
            return;
        }
        environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE, defaults()));
    }

    static Map<String, Object> defaults() {
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("spring.datasource.hikari.data-source-properties.logServerErrorDetail", "false");
        defaults.put("jdbc.includes", "QUERY");
        defaults.put("jdbc.resultset-operations.enabled", "false");
        defaults.put("jdbc.datasource-proxy.include-parameter-values", "false");
        defaults.put("jdbc.datasource-proxy.query.enable-logging", "false");
        defaults.put("jdbc.datasource-proxy.slow-query.enable-logging", "false");
        return defaults;
    }
}
