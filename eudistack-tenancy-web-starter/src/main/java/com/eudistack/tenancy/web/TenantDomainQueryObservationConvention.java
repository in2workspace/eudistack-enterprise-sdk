package com.eudistack.tenancy.web;

import com.eudistack.observability.PersonalDataMask;
import com.eudistack.tenancy.TenantContextKeys;

import io.micrometer.common.KeyValue;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.Observation;
import net.ttddyy.observation.tracing.QueryContext;
import net.ttddyy.observation.tracing.QueryObservationConvention;

/**
 * The convention of the JDBC query span (design AD-2 and AD-7): the one it decorates ({@code db.query.text} and the
 * rest of the OpenTelemetry attributes) plus {@code tenantDomain}, read from {@link TenantContext}, or
 * {@value #PLATFORM} without a tenant. It is a high-cardinality attribute: on the span, not on the metric, which
 * already carries {@code tenant}. Every high-cardinality value of the delegate, {@code db.query.text} among them, goes
 * through {@link PersonalDataMask}: a literal written into the statement is masked like a log line, as on R2DBC.
 */
public class TenantDomainQueryObservationConvention implements QueryObservationConvention {

    /** The value without a tenant. */
    public static final String PLATFORM = "platform";

    private final QueryObservationConvention delegate;

    public TenantDomainQueryObservationConvention(QueryObservationConvention delegate) {
        this.delegate = delegate;
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
        return delegate.supportsContext(context);
    }

    @Override
    public String getName() {
        return delegate.getName();
    }

    @Override
    public String getContextualName(QueryContext context) {
        return delegate.getContextualName(context);
    }

    @Override
    public KeyValues getLowCardinalityKeyValues(QueryContext context) {
        return delegate.getLowCardinalityKeyValues(context);
    }

    @Override
    public KeyValues getHighCardinalityKeyValues(QueryContext context) {
        KeyValues masked = KeyValues.empty();
        for (KeyValue keyValue : delegate.getHighCardinalityKeyValues(context)) {
            masked = masked.and(KeyValue.of(keyValue.getKey(), PersonalDataMask.apply(keyValue.getValue())));
        }
        return masked.and(KeyValue.of(TenantContextKeys.TENANT, TenantContext.current().orElse(PLATFORM)));
    }
}
