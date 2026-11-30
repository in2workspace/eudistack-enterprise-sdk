package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;

class TenantTransactionsTest {

    @Test
    void requireSameTenant_sameTenant_passes() {
        // Act & Assert
        assertThatCode(() -> TenantTransactions.requireSameTenant("acme", "acme")).doesNotThrowAnyException();
        assertThatCode(() -> TenantTransactions.requireSameTenant(TenantTransactions.NO_TENANT,
                TenantTransactions.NO_TENANT)).doesNotThrowAnyException();
    }

    @Test
    void requireSameTenant_otherTenant_throwsNamingBoth() {
        // Act & Assert
        assertThatIllegalStateException()
                .isThrownBy(() -> TenantTransactions.requireSameTenant("acme", "other"))
                .withMessageContaining("'acme'").withMessageContaining("'other'");
    }

    @Test
    void requireSameTenant_tenantAfterNone_throws() {
        // Act & Assert
        assertThatIllegalStateException()
                .isThrownBy(() -> TenantTransactions.requireSameTenant(TenantTransactions.NO_TENANT, "acme"))
                .withMessageContaining("'none'");
    }
}
