package com.eudistack.observability;

import com.eudistack.tenancy.TenantContextKeys;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;
import org.slf4j.MDC;

/**
 * Adds the low-cardinality key {@value #TENANT_KEY} to every observation, so the root span and its metric
 * ({@code http.server.requests}) carry the tenant (design AD-2). The slug is the one the tenancy starter left on the
 * observation context under {@code tenantDomain}, or else the one in the MDC; without a tenant the value is
 * {@value #PLATFORM}. The key {@code tenant.id} is never written.
 */
public class TenantObservationFilter implements ObservationFilter {

    /** The tag of the span and of the metric. */
    public static final String TENANT_KEY = "tenant";

    /** The value when no tenant is resolved (routes excluded from the tenant filter, tasks without a tenant). */
    public static final String PLATFORM = "platform";

    @Override
    public Observation.Context map(Observation.Context context) {
        return context.addLowCardinalityKeyValue(KeyValue.of(TENANT_KEY, tenantOf(context)));
    }

    /** The tenant of the observation: the context first, then the MDC, then {@value #PLATFORM}. */
    public static String tenantOf(Observation.Context context) {
        Object fromContext = context.get(TenantContextKeys.TENANT);
        if (fromContext instanceof String slug && !slug.isBlank()) {
            return slug;
        }
        String fromMdc = MDC.get(TenantContextKeys.TENANT);
        return fromMdc == null || fromMdc.isBlank() ? PLATFORM : fromMdc;
    }
}
