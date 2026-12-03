package com.eudistack.observability;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * The Actuator and export defaults of the platform (design AD-3 and AD-4). They go in a property source of the lowest
 * precedence, so a value the service sets in its configuration or in the environment always wins (EC-02) and the
 * defaults it does not set still apply.
 *
 * <p>The three signals are off unless {@code MANAGEMENT_OTLP_TRACING_EXPORT_ENABLED},
 * {@code MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED} or {@code MANAGEMENT_OTLP_LOGGING_EXPORT_ENABLED} turn them on.
 */
public class EudistackObservabilityEnvironmentPostProcessor implements EnvironmentPostProcessor {

    /** The name of the property source with the defaults. */
    public static final String PROPERTY_SOURCE = "eudistackObservabilityDefaults";

    /** The JVM and scheduler meters the platform does not export (AD-4). */
    static final List<String> DISABLED_METERS = List.of(
            "jvm.buffer",
            "jvm.classes",
            "jvm.compilation",
            "jvm.gc.memory.promoted",
            "jvm.gc.memory.allocated",
            "jvm.gc.max.data.size",
            "jvm.gc.live.data.size",
            "jvm.gc.overhead",
            "tasks.scheduled.execution.active");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.getPropertySources().contains(PROPERTY_SOURCE)) {
            return;
        }
        environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE, defaults()));
    }

    static Map<String, Object> defaults() {
        Map<String, Object> defaults = new LinkedHashMap<>();
        // AD-3: the three signals are off until the environment turns them on.
        defaults.put("management.otlp.tracing.export.enabled", "false");
        defaults.put("management.otlp.metrics.export.enabled", "false");
        defaults.put("management.otlp.logging.export.enabled", "false");
        defaults.put("management.tracing.sampling.probability", "${OTEL_SAMPLING_PROBABILITY:1.0}");
        // AD-4.
        defaults.put("management.tracing.propagation.type", "w3c");
        defaults.put("management.otlp.metrics.export.step", "5s");
        defaults.put("management.metrics.enable.all", "true");
        DISABLED_METERS.forEach(meter -> defaults.put("management.metrics.enable." + meter, "false"));
        defaults.put("management.metrics.distribution.percentiles.http.server.requests", "0.5,0.95,0.99");
        defaults.put("management.metrics.distribution.minimum-expected-value.http.server.requests", "10ms");
        defaults.put("management.metrics.distribution.maximum-expected-value.http.server.requests", "5s");
        defaults.put("management.endpoints.web.base-path", "/");
        defaults.put("management.endpoints.web.exposure.include", "health,prometheus");
        return defaults;
    }
}
