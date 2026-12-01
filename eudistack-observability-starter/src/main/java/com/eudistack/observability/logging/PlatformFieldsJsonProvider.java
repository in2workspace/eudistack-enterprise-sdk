package com.eudistack.observability.logging;

import java.util.Map;

import com.eudistack.observability.TenantObservationFilter;
import com.eudistack.tenancy.TenantContextKeys;

import ch.qos.logback.classic.spi.ILoggingEvent;
import net.logstash.logback.composite.AbstractJsonProvider;
import tools.jackson.core.JsonGenerator;

/**
 * The fields of the platform contract on every JSON line (design AD-2 and AD-5): {@code tenantDomain} and its copy
 * {@code tenant} ({@code platform} without a tenant), and {@code trace_id} and {@code span_id} from the MDC that
 * Micrometer Tracing fills (empty without a trace).
 */
public class PlatformFieldsJsonProvider extends AbstractJsonProvider<ILoggingEvent> {

    static final String TRACE_ID = "traceId";
    static final String SPAN_ID = "spanId";

    @Override
    public void writeTo(JsonGenerator generator, ILoggingEvent event) {
        Map<String, String> mdc = event.getMDCPropertyMap();
        String tenant = mdc.get(TenantContextKeys.TENANT);
        if (tenant == null || tenant.isBlank()) {
            tenant = TenantObservationFilter.PLATFORM;
        }
        generator.writeStringProperty(TenantContextKeys.TENANT, tenant);
        generator.writeStringProperty(TenantObservationFilter.TENANT_KEY, tenant);
        generator.writeStringProperty("trace_id", mdc.getOrDefault(TRACE_ID, ""));
        generator.writeStringProperty("span_id", mdc.getOrDefault(SPAN_ID, ""));
    }
}
