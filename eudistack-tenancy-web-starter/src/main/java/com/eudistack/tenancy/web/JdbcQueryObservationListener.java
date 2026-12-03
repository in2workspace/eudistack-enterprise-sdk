package com.eudistack.tenancy.web;

import java.sql.SQLException;
import java.util.List;
import java.util.function.Supplier;

import com.eudistack.tenancy.TenantContextKeys;

import io.micrometer.observation.ObservationRegistry;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.observation.tracing.DataSourceObservationListener;
import net.ttddyy.observation.tracing.QueryContext;

/**
 * The listener of the JDBC query span (design AD-7, ac.md NFR-3):
 *
 * <ul>
 *   <li>It leaves the tenant on the observation context under {@code tenantDomain}, so the {@code tenant} tag of the
 *       span and its metric is the tenant of the statement, not the one of the MDC (review EUD-379 W2).</li>
 *   <li>A failed statement reaches the span as its type and SQLSTATE only. The main message of PostgreSQL can hold
 *       the bound value (22P02, 22007, 22003: {@code invalid input syntax for type integer: "..."}), and
 *       {@code logServerErrorDetail=false} only removes the {@code Detail}. The service still gets the original
 *       exception: only the copy handed to the observation changes.</li>
 * </ul>
 */
public class JdbcQueryObservationListener extends DataSourceObservationListener {

    public JdbcQueryObservationListener(Supplier<ObservationRegistry> registry) {
        super(registry);
    }

    @Override
    public void beforeQuery(ExecutionInfo executionInfo, List<QueryInfo> queryInfoList) {
        super.beforeQuery(executionInfo, queryInfoList);
        QueryContext context = executionInfo.getCustomValue(QueryContext.class.getName(), QueryContext.class);
        if (context != null) {
            context.put(TenantContextKeys.TENANT,
                    TenantContext.current().orElse(TenantDomainQueryObservationConvention.PLATFORM));
        }
    }

    @Override
    public void afterQuery(ExecutionInfo executionInfo, List<QueryInfo> queryInfoList) {
        Throwable original = executionInfo.getThrowable();
        if (original == null) {
            super.afterQuery(executionInfo, queryInfoList);
            return;
        }
        executionInfo.setThrowable(QueryFailure.of(original));
        try {
            super.afterQuery(executionInfo, queryInfoList);
        } finally {
            executionInfo.setThrowable(original);
        }
    }

    /** What the span keeps of a failed statement: the type and the SQLSTATE, never the message of the server. */
    static final class QueryFailure extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private QueryFailure(String message) {
            super(message, null, false, false);
        }

        static QueryFailure of(Throwable failure) {
            String state = failure instanceof SQLException sql ? sql.getSQLState() : null;
            return new QueryFailure(failure.getClass().getName() + (state == null ? "" : ": SQLSTATE " + state));
        }
    }
}
