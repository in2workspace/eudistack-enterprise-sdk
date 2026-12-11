package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import net.ttddyy.observation.tracing.QueryContext;
import net.ttddyy.observation.tracing.QueryObservationConvention;
import org.junit.jupiter.api.Test;

/** AC-02, EC-01, NFR-3: the query span carries tenantDomain, or platform without a tenant, and masked values. */
class TenantDomainQueryObservationConventionTest {

    private final TenantDomainQueryObservationConvention convention =
            new TenantDomainQueryObservationConvention(new QueryObservationConvention() {
            });

    @Test
    void highCardinality_tenantBound_addsTenantDomain() {
        // Arrange
        QueryContext context = new QueryContext();
        context.getQueries().add("SELECT 1 WHERE x = ?");
        KeyValue[] seen = new KeyValue[1];

        // Act
        TenantContext.runWithTenant("a", () -> seen[0] = convention.getHighCardinalityKeyValues(context).stream()
                .filter(keyValue -> keyValue.getKey().equals("tenantDomain")).findFirst().orElseThrow());

        // Assert
        assertThat(seen[0].getValue()).isEqualTo("a");
        assertThat(convention.getHighCardinalityKeyValues(context).stream().map(KeyValue::getValue))
                .contains("SELECT 1 WHERE x = ?");
    }

    @Test
    void highCardinality_literalInTheStatement_isMasked() {
        // Arrange: the base convention of datasource-micrometer writes the statement as it is.
        QueryContext context = new QueryContext();
        context.getQueries().add("SELECT 1 FROM person WHERE email = 'x@y.es'");

        // Act & Assert
        assertThat(convention.getHighCardinalityKeyValues(context).stream().map(KeyValue::getValue))
                .contains("SELECT 1 FROM person WHERE email = '***'")
                .noneMatch(value -> value.contains("x@y.es"));
    }

    @Test
    void highCardinality_noTenant_isPlatform() {
        // Act & Assert
        assertThat(convention.getHighCardinalityKeyValues(new QueryContext()))
                .contains(KeyValue.of("tenantDomain", "platform"));
    }

    @Test
    void delegate_nameAndSupport_areTheDelegates() {
        // Act & Assert
        assertThat(convention.getName()).isEqualTo("jdbc.query");
        assertThat(convention.supportsContext(new QueryContext())).isTrue();
        assertThat(convention.supportsContext(new Observation.Context())).isFalse();
        assertThat(convention.getLowCardinalityKeyValues(new QueryContext())).isEmpty();
    }
}
