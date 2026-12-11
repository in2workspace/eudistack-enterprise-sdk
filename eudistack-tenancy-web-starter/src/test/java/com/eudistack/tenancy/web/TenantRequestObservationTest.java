package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.TimeUnit;

import com.eudistack.observability.EudistackObservabilityEnvironmentPostProcessor;
import com.eudistack.observability.autoconfigure.ObservabilityAutoConfiguration;
import com.eudistack.tenancy.testing.TenancyProperties;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import jakarta.servlet.http.HttpServlet;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.autoconfigure.observation.ObservationAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.opentelemetry.OpenTelemetryAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryEventPublisherBeansApplicationListener;
import org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ServerHttpObservationFilter;

/**
 * AC-12: an HTTP request of tenant "a" through the Servlet filter chain, with the observation, the tracer and the
 * meter registry of Spring Boot, leaves the tag {@code tenant} on the root span and on {@code http.server.requests}.
 */
class TenantRequestObservationTest {

    private static final String TENANT_ID = "tenant.id";

    private final InMemorySpanExporter spans = InMemorySpanExporter.create();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> {
                OpenTelemetryEventPublisherBeansApplicationListener.addWrapper();
                new EudistackObservabilityEnvironmentPostProcessor()
                        .postProcessEnvironment(context.getEnvironment(), new SpringApplication());
            })
            .withConfiguration(AutoConfigurations.of(
                    ObservabilityAutoConfiguration.class,
                    ObservationAutoConfiguration.class,
                    OpenTelemetryAutoConfiguration.class,
                    MicrometerTracingAutoConfiguration.class,
                    OpenTelemetryTracingAutoConfiguration.class))
            .withBean(InMemorySpanExporter.class, () -> spans)
            .withBean(MeterRegistry.class, () -> meters)
            .withPropertyValues("spring.application.name=request-it");

    @Test
    void request_tenantA_rootSpanAndHttpServerRequestsCarryTheTenantTagAndNoTenantId() {
        runner.run(context -> {
            // Arrange: the chain of a service: the server observation, then the tenant filter, then the servlet.
            ObservationRegistry registry = context.getBean(ObservationRegistry.class);
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/credentials");
            request.addHeader("X-Tenant", "a");
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain(new HttpServlet() { },
                    new ServerHttpObservationFilter(registry),
                    new TenantDomainFilter(TenancyProperties.multiTenant("_obs"), slug -> "a".equals(slug)));

            // Act: the observation closes when the chain returns.
            chain.doFilter(request, response);
            context.getBean(SdkTracerProvider.class).forceFlush().join(10, TimeUnit.SECONDS);

            // Assert: the root span.
            List<SpanData> roots = spans.getFinishedSpanItems().stream()
                    .filter(span -> !span.getParentSpanContext().isValid()).toList();
            assertThat(roots).hasSize(1);
            SpanData root = roots.getFirst();
            assertThat(root.getAttributes().get(AttributeKey.stringKey("tenant"))).isEqualTo("a");
            assertThat(root.getAttributes().asMap().keySet()).extracting(AttributeKey::getKey)
                    .doesNotContain(TENANT_ID);

            // Assert: the metric.
            Timer timer = meters.find("http.server.requests").timer();
            assertThat(timer).isNotNull();
            assertThat(timer.getId().getTags()).contains(Tag.of("tenant", "a"));
            assertThat(timer.getId().getTags()).extracting(Tag::getKey).doesNotContain(TENANT_ID);
        });
    }
}
