package com.eudistack.tenancy.webflux;

import java.util.stream.Collectors;

import com.eudistack.observability.PersonalDataMask;
import com.eudistack.tenancy.TenantContextKeys;

import io.micrometer.common.KeyValue;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.r2dbc.proxy.core.QueryExecutionInfo;
import io.r2dbc.proxy.observation.ObservationProxyExecutionListener;
import io.r2dbc.proxy.observation.QueryContext;
import io.r2dbc.proxy.observation.QueryObservationConvention;
import io.r2dbc.spi.ConnectionFactory;
import reactor.util.context.ContextView;

/**
 * The R2DBC query span (design AD-7): one per statement, child of the observation of the request, with the
 * statement and its parameter markers in {@code db.query.text} and the tenant of the Reactor Context in
 * {@code tenantDomain} ({@value #PLATFORM} without one). Bound values are never read, there is no event per row, and
 * an error is recorded by its type and its first line, masked, without the {@code Detail} of the server.
 */
public class TenantQueryObservationListener extends ObservationProxyExecutionListener {

    /** The attribute with the statement. */
    public static final String DB_QUERY_TEXT = "db.query.text";

    /** The value without a tenant. */
    public static final String PLATFORM = "platform";

    public TenantQueryObservationListener(ObservationRegistry registry, ConnectionFactory connectionFactory) {
        super(registry, connectionFactory, null, null);
        setIncludeParameterValues(false);
        setQueryObservationConvention(new QueryTextConvention());
    }

    @Override
    public void beforeQuery(QueryExecutionInfo executionInfo) {
        super.beforeQuery(executionInfo);
        Observation observation = executionInfo.getValueStore().get(Observation.class, Observation.class);
        if (observation == null) {
            return;
        }
        String tenant = tenantOf(executionInfo);
        observation.getContext().put(TenantContextKeys.TENANT, tenant);
        observation.highCardinalityKeyValue(TenantContextKeys.TENANT, tenant);
    }

    @Override
    public void afterQuery(QueryExecutionInfo executionInfo) {
        Observation observation = executionInfo.getValueStore().get(Observation.class, Observation.class);
        if (observation == null) {
            return;
        }
        Throwable failure = executionInfo.getThrowable();
        if (failure != null) {
            observation.error(QueryFailure.of(failure));
        }
        observation.stop();
    }

    @Override
    public void eachQueryResult(QueryExecutionInfo executionInfo) {
        // No event per row: the span does not describe the result.
    }

    private static String tenantOf(QueryExecutionInfo executionInfo) {
        ContextView context = executionInfo.getValueStore().get(ContextView.class, ContextView.class);
        Object tenant = context == null ? null : context.getOrDefault(TenantContextKeys.TENANT, null);
        return tenant instanceof String slug && !slug.isBlank() ? slug : PLATFORM;
    }

    /** Only the statement: no thread name, no connection name, no parameters. */
    static final class QueryTextConvention implements QueryObservationConvention {

        @Override
        public KeyValues getLowCardinalityKeyValues(QueryContext context) {
            return KeyValues.empty();
        }

        @Override
        public KeyValues getHighCardinalityKeyValues(QueryContext context) {
            // A literal written into the statement itself is masked like a log line.
            String text = context.getQueries().stream().map(PersonalDataMask::apply)
                    .collect(Collectors.joining("; "));
            return KeyValues.of(KeyValue.of(DB_QUERY_TEXT, text));
        }
    }

    /**
     * What the span keeps of a failed statement: the type and the first line of the message, masked. The server
     * {@code Detail}, which can hold the values of the row, and the cause are left out.
     */
    static final class QueryFailure extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private QueryFailure(String message) {
            super(message, null, false, false);
        }

        static QueryFailure of(Throwable failure) {
            String message = failure.getMessage() == null ? "" : failure.getMessage();
            int end = message.indexOf('\n');
            String firstLine = end < 0 ? message : message.substring(0, end);
            int detail = firstLine.indexOf("Detail:");
            if (detail >= 0) {
                firstLine = firstLine.substring(0, detail).strip();
            }
            return new QueryFailure(failure.getClass().getName() + ": " + PersonalDataMask.apply(firstLine));
        }
    }
}
