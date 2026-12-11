package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/** AC-04, EC-02: the JDBC defaults of the Servlet starter, below what the service sets. */
class WebObservabilityEnvironmentPostProcessorTest {

    private static final String DETAIL = "spring.datasource.hikari.data-source-properties.logServerErrorDetail";

    @Test
    void postProcessEnvironment_serviceSetsNothing_turnsTheServerDetailOffAndObservesOnlyQueries() {
        // Arrange
        StandardEnvironment environment = new StandardEnvironment();

        // Act
        new WebObservabilityEnvironmentPostProcessor().postProcessEnvironment(environment, new SpringApplication());

        // Assert
        assertThat(environment.getProperty(DETAIL)).isEqualTo("false");
        assertThat(environment.getProperty("jdbc.includes")).isEqualTo("QUERY");
        assertThat(environment.getProperty("jdbc.datasource-proxy.include-parameter-values")).isEqualTo("false");
        assertThat(environment.getProperty("jdbc.resultset-operations.enabled")).isEqualTo("false");
    }

    @Test
    void postProcessEnvironment_serviceSetsItsOwnDetail_keepsIt() {
        // Arrange
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("service", Map.of(DETAIL, "true")));

        // Act
        new WebObservabilityEnvironmentPostProcessor().postProcessEnvironment(environment, new SpringApplication());
        new WebObservabilityEnvironmentPostProcessor().postProcessEnvironment(environment, new SpringApplication());

        // Assert
        assertThat(environment.getProperty(DETAIL)).isEqualTo("true");
        assertThat(environment.getProperty("jdbc.includes")).isEqualTo("QUERY");
    }
}
