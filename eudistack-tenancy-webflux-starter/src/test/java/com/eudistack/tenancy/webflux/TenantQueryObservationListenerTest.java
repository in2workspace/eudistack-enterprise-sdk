package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import io.r2dbc.proxy.observation.QueryContext;
import io.r2dbc.spi.R2dbcBadGrammarException;
import io.r2dbc.spi.R2dbcException;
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
    void queryFailure_serverMessage_isLeftOutAndTheSqlStateKept() {
        // Arrange: the main message of the server holds the bound value.
        R2dbcException failure = new R2dbcBadGrammarException(
                "invalid input syntax for type uuid: \"Juan Garcia Lopez\"\nDetail: x@y.es", "22P02");

        // Act
        RuntimeException kept = TenantQueryObservationListener.QueryFailure.of(failure);

        // Assert
        assertThat(kept.getMessage())
                .isEqualTo("io.r2dbc.spi.R2dbcBadGrammarException: SQLSTATE 22P02")
                .doesNotContain("Juan").doesNotContain("x@y.es");
        assertThat(kept.getCause()).isNull();
        assertThat(kept.getStackTrace()).isEmpty();
    }

    @Test
    void queryFailure_notAnR2dbcException_keepsOnlyTheType() {
        // Act & Assert
        assertThat(TenantQueryObservationListener.QueryFailure.of(new IllegalStateException("x@y.es")).getMessage())
                .isEqualTo("java.lang.IllegalStateException");
    }
}
