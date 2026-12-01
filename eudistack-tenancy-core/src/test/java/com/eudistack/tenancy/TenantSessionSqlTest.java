package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TenantSessionSqlTest {

    // EC-01
    @Test
    void setRole_validSlug_quotesTheTenantRole() {
        // Act & Assert
        assertThat(TenantSessionSql.setRole("acme-1")).isEqualTo("SET LOCAL ROLE \"role_tenant_acme-1\"");
    }

    // EC-01
    @Test
    void setSearchPath_validSchema_quotesItKeepsPublicAndPutsPgTempLast() {
        // Act & Assert
        assertThat(TenantSessionSql.setSearchPath("acme-1_issuer"))
                .isEqualTo("SET LOCAL search_path TO \"acme-1_issuer\", public, pg_temp");
    }

    @Test
    void forTenant_validIdentifiers_joinsBothStatements() {
        // Act & Assert
        assertThat(TenantSessionSql.forTenant("acme", "acme_issuer"))
                .isEqualTo("SET LOCAL ROLE \"role_tenant_acme\"; "
                        + "SET LOCAL search_path TO \"acme_issuer\", public, pg_temp");
    }

    @Test
    void forTenant_invalidIdentifier_throwsIllegalArgument() {
        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSessionSql.forTenant("Acme", "acme_issuer"));
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSessionSql.forTenant("acme", "acme\"_issuer"));
    }

    @Test
    void withoutTenant_always_resetsTheRoleAndHasNoTenantSchema() {
        // Act & Assert
        assertThat(TenantSessionSql.withoutTenant())
                .isEqualTo("SET LOCAL ROLE NONE; SET LOCAL search_path TO public, pg_temp");
    }

    // EC-01
    @ParameterizedTest
    @ValueSource(strings = {"Acme", "acme\"", "acme'; RESET ROLE; --"})
    void setRole_invalidSlug_throwsIllegalArgument(String slug) {
        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSessionSql.setRole(slug));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"Acme_issuer", "acme\"_issuer", "1acme", "a.b"})
    void setSearchPath_invalidSchema_throwsIllegalArgument(String schema) {
        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSessionSql.setSearchPath(schema));
    }

    @Test
    void requireSchema_fixedSchema_returnsIt() {
        // Act & Assert
        assertThat(TenantSessionSql.requireSchema("cgcom_adapter")).isEqualTo("cgcom_adapter");
    }
}
