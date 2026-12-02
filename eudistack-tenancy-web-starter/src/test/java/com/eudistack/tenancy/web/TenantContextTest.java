package com.eudistack.tenancy.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.eudistack.tenancy.TenantContextKeys;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** AC-15: work opened with runWithTenant logs with its tenant, and leaves the MDC of the thread as it was. */
class TenantContextTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void runWithTenant_noTenantBefore_putsTheTenantInTheMdcAndRemovesIt() {
        // Arrange
        String[] seen = new String[1];

        // Act
        TenantContext.runWithTenant("a", () -> seen[0] = MDC.get(TenantContextKeys.TENANT));

        // Assert
        assertThat(seen[0]).isEqualTo("a");
        assertThat(MDC.get(TenantContextKeys.TENANT)).isNull();
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    void runWithTenant_taskFails_restoresThePreviousTenant() {
        // Arrange
        MDC.put(TenantContextKeys.TENANT, "b");

        // Act
        assertThatIllegalStateException().isThrownBy(() -> TenantContext.runWithTenant("a", () -> {
            throw new IllegalStateException("boom");
        }));

        // Assert
        assertThat(MDC.get(TenantContextKeys.TENANT)).isEqualTo("b");
    }
}
