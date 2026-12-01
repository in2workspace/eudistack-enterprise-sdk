package com.eudistack.tenancy.webflux.autoconfigure;

import org.springframework.boot.autoconfigure.AutoConfigurationImportFilter;
import org.springframework.boot.autoconfigure.AutoConfigurationMetadata;

/**
 * Leaves out Spring Boot's R2DBC observation (design AD-7, risk of the duplicated span). Boot adds its observation
 * listener to the proxy it builds around the pool, below the tenancy, so the span would not see
 * {@code SET LOCAL} nor {@code tenantDomain}, and every statement would have two spans with the proxy of this
 * starter. The R2DBC query span of a service with this starter is the one of
 * {@link com.eudistack.tenancy.webflux.TenantQueryObservationListener}.
 */
public class R2dbcObservationImportFilter implements AutoConfigurationImportFilter {

    static final String BOOT_R2DBC_OBSERVATION =
            "org.springframework.boot.actuate.autoconfigure.r2dbc.R2dbcObservationAutoConfiguration";

    @Override
    public boolean[] match(String[] autoConfigurationClasses, AutoConfigurationMetadata metadata) {
        boolean[] matches = new boolean[autoConfigurationClasses.length];
        for (int i = 0; i < autoConfigurationClasses.length; i++) {
            matches[i] = !BOOT_R2DBC_OBSERVATION.equals(autoConfigurationClasses[i]);
        }
        return matches;
    }
}
