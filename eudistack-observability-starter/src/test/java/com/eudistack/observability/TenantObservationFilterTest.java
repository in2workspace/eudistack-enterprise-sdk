package com.eudistack.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.eudistack.tenancy.TenantContextKeys;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** AC-12, EC-01: the low-cardinality tag tenant of the root span and of its metric. */
class TenantObservationFilterTest {

    private final TenantObservationFilter filter = new TenantObservationFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void map_tenantOnTheContext_tagsTenantWithoutTenantId() {
        // Arrange
        Observation.Context context = new Observation.Context();
        context.put(TenantContextKeys.TENANT, "a");

        // Act
        Observation.Context mapped = filter.map(context);

        // Assert
        assertThat(mapped.getLowCardinalityKeyValue("tenant")).isEqualTo(KeyValue.of("tenant", "a"));
        assertThat(mapped.getLowCardinalityKeyValue("tenant.id")).isNull();
        assertThat(mapped.getHighCardinalityKeyValue("tenant.id")).isNull();
    }

    @Test
    void map_tenantOnlyInTheMdc_tagsTheMdcTenant() {
        // Arrange
        MDC.put(TenantContextKeys.TENANT, "b");

        // Act
        Observation.Context mapped = filter.map(new Observation.Context());

        // Assert
        assertThat(mapped.getLowCardinalityKeyValue("tenant").getValue()).isEqualTo("b");
    }

    @Test
    void map_contextAndMdc_prefersTheContext() {
        // Arrange
        MDC.put(TenantContextKeys.TENANT, "b");
        Observation.Context context = new Observation.Context();
        context.put(TenantContextKeys.TENANT, "a");

        // Act & Assert
        assertThat(filter.map(context).getLowCardinalityKeyValue("tenant").getValue()).isEqualTo("a");
    }

    @Test
    void map_noTenant_tagsPlatform() {
        // Arrange
        Observation.Context context = new Observation.Context();
        context.put(TenantContextKeys.TENANT, " ");
        MDC.put(TenantContextKeys.TENANT, "");

        // Act & Assert
        assertThat(filter.map(context).getLowCardinalityKeyValue("tenant").getValue()).isEqualTo("platform");
    }
}
