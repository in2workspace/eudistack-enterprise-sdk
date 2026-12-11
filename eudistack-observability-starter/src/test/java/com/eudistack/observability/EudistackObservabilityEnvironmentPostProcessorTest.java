package com.eudistack.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/** AC-10, AC-11, EC-02: the defaults of the platform, below whatever the service sets. */
class EudistackObservabilityEnvironmentPostProcessorTest {

    private final EudistackObservabilityEnvironmentPostProcessor processor =
            new EudistackObservabilityEnvironmentPostProcessor();

    @Test
    void postProcessEnvironment_serviceSetsNothing_appliesTheActuatorDefaults() {
        // Arrange
        StandardEnvironment environment = new StandardEnvironment();

        // Act
        processor.postProcessEnvironment(environment, new SpringApplication());

        // Assert
        assertThat(environment.getProperty("management.tracing.propagation.type")).isEqualTo("w3c");
        assertThat(environment.getProperty("management.metrics.enable.all")).isEqualTo("true");
        assertThat(EudistackObservabilityEnvironmentPostProcessor.DISABLED_METERS).containsExactly(
                "jvm.buffer", "jvm.classes", "jvm.compilation", "jvm.gc.memory.promoted",
                "jvm.gc.memory.allocated", "jvm.gc.max.data.size", "jvm.gc.live.data.size", "jvm.gc.overhead",
                "tasks.scheduled.execution.active");
        EudistackObservabilityEnvironmentPostProcessor.DISABLED_METERS.forEach(meter ->
                assertThat(environment.getProperty("management.metrics.enable." + meter)).isEqualTo("false"));
        assertThat(environment.getProperty("management.metrics.distribution.percentiles.http.server.requests"))
                .isEqualTo("0.5,0.95,0.99");
        assertThat(environment.getProperty(
                "management.metrics.distribution.minimum-expected-value.http.server.requests")).isEqualTo("10ms");
        assertThat(environment.getProperty(
                "management.metrics.distribution.maximum-expected-value.http.server.requests")).isEqualTo("5s");
        assertThat(environment.getProperty("management.otlp.metrics.export.step")).isEqualTo("5s");
        assertThat(environment.getProperty("management.endpoints.web.base-path")).isEqualTo("/");
        assertThat(environment.getProperty("management.endpoints.web.exposure.include"))
                .isEqualTo("health,prometheus");
    }

    @Test
    void postProcessEnvironment_noVariable_leavesTheThreeSignalsOff() {
        // Arrange
        StandardEnvironment environment = new StandardEnvironment();

        // Act
        processor.postProcessEnvironment(environment, new SpringApplication());

        // Assert
        assertThat(environment.getProperty("management.otlp.tracing.export.enabled")).isEqualTo("false");
        assertThat(environment.getProperty("management.otlp.metrics.export.enabled")).isEqualTo("false");
        assertThat(environment.getProperty("management.otlp.logging.export.enabled")).isEqualTo("false");
    }

    @Test
    void postProcessEnvironment_serviceSetsValues_keepsThemAndTheRestOfTheDefaults() {
        // Arrange
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("service", Map.of(
                "management.otlp.metrics.export.step", "10s",
                "management.metrics.enable.jvm.threads", "false",
                "management.metrics.enable.jvm.buffer", "true")));

        // Act
        processor.postProcessEnvironment(environment, new SpringApplication());

        // Assert
        assertThat(environment.getProperty("management.otlp.metrics.export.step")).isEqualTo("10s");
        assertThat(environment.getProperty("management.metrics.enable.jvm.threads")).isEqualTo("false");
        assertThat(environment.getProperty("management.metrics.enable.jvm.buffer")).isEqualTo("true");
        assertThat(environment.getProperty("management.metrics.enable.jvm.classes")).isEqualTo("false");
        assertThat(environment.getProperty("management.tracing.propagation.type")).isEqualTo("w3c");
    }

    @Test
    void postProcessEnvironment_samplingVariable_reachesTheSamplingProbability() {
        // Arrange
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("env",
                Map.of("OTEL_SAMPLING_PROBABILITY", "0.25")));

        // Act
        processor.postProcessEnvironment(environment, new SpringApplication());

        // Assert
        assertThat(environment.getProperty("management.tracing.sampling.probability")).isEqualTo("0.25");
    }

    @Test
    void postProcessEnvironment_calledTwice_addsTheDefaultsOnce() {
        // Arrange
        StandardEnvironment environment = new StandardEnvironment();

        // Act
        processor.postProcessEnvironment(environment, new SpringApplication());
        processor.postProcessEnvironment(environment, new SpringApplication());

        // Assert
        assertThat(environment.getPropertySources().stream()
                .filter(source -> EudistackObservabilityEnvironmentPostProcessor.PROPERTY_SOURCE
                        .equals(source.getName())))
                .hasSize(1);
    }
}
