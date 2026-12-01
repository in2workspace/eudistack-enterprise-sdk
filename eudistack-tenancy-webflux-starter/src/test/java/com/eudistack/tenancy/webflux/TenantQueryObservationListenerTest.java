package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import io.r2dbc.proxy.observation.QueryContext;
import org.junit.jupiter.api.Test;

/** AC-03, AC-04: what the R2DBC span keeps of a statement and of its failure. */
class TenantQueryObservationListenerTest {

    @Test
    void convention_statement_isTheOnlyHighCardinalityValue() {
        // Arrange
        QueryContext context = new QueryContext();
        context.getQueries().add("SELECT * FROM person WHERE email = $1");
        context.getParams().add("(x@y.es)");

        // Act & Assert
        assertThat(new TenantQueryObservationListener.QueryTextConvention().getHighCardinalityKeyValues(context))
                .containsExactly(KeyValue.of("db.query.text", "SELECT * FROM person WHERE email = $1"));
        assertThat(new TenantQueryObservationListener.QueryTextConvention().getLowCardinalityKeyValues(context))
                .isEmpty();
    }

    @Test
    void convention_literalWithPersonalData_isMasked() {
        // Arrange
        QueryContext context = new QueryContext();
        context.getQueries().add("SELECT 1 FROM person WHERE email = 'x@y.es'");

        // Act & Assert
        assertThat(new TenantQueryObservationListener.QueryTextConvention().getHighCardinalityKeyValues(context)
                .stream().findFirst().orElseThrow().getValue()).doesNotContain("x@y.es");
    }

    @Test
    void queryFailure_serverDetail_isLeftOut() {
        // Arrange
        IllegalStateException failure = new IllegalStateException(
                "duplicate key value violates unique constraint \"person_email_key\" Detail: Key (email)=(x@y.es)"
                        + " already exists.\nmore", new RuntimeException("x@y.es"));

        // Act
        RuntimeException kept = TenantQueryObservationListener.QueryFailure.of(failure);

        // Assert
        assertThat(kept.getMessage()).isEqualTo("java.lang.IllegalStateException: duplicate key value violates "
                + "unique constraint \"person_email_key\"");
        assertThat(kept.getCause()).isNull();
        assertThat(kept.getStackTrace()).isEmpty();
    }

    @Test
    void queryFailure_noMessage_keepsTheType() {
        // Act & Assert
        assertThat(TenantQueryObservationListener.QueryFailure.of(new IllegalStateException()).getMessage())
                .isEqualTo("java.lang.IllegalStateException: ");
    }
}
