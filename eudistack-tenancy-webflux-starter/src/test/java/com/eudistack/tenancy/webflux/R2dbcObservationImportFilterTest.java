package com.eudistack.tenancy.webflux;

import static org.assertj.core.api.Assertions.assertThat;

import com.eudistack.tenancy.webflux.autoconfigure.R2dbcObservationImportFilter;

import org.junit.jupiter.api.Test;

/** AC-05, NFR-4: Spring Boot's R2DBC observation is left out, so a statement has one span. */
class R2dbcObservationImportFilterTest {

    @Test
    void match_bootR2dbcObservation_isLeftOutAndTheRestKept() {
        // Act
        boolean[] matches = new R2dbcObservationImportFilter().match(new String[] {
            "org.springframework.boot.actuate.autoconfigure.r2dbc.R2dbcObservationAutoConfiguration",
            "org.springframework.boot.autoconfigure.r2dbc.R2dbcAutoConfiguration",
            "org.springframework.boot.autoconfigure.r2dbc.R2dbcProxyAutoConfiguration",
        }, null);

        // Assert
        assertThat(matches).containsExactly(false, true, true);
    }
}
