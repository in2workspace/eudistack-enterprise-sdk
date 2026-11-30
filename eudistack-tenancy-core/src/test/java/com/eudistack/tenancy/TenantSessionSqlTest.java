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
    void setRoleQuotesTheTenantRole() {
        assertThat(TenantSessionSql.setRole("acme-1")).isEqualTo("SET LOCAL ROLE \"role_tenant_acme-1\"");
    }

    // EC-01
    @Test
    void setSearchPathQuotesTheSchemaAndKeepsPublic() {
        assertThat(TenantSessionSql.setSearchPath("acme-1_issuer"))
                .isEqualTo("SET LOCAL search_path TO \"acme-1_issuer\", public");
    }

    @Test
    void forTenantJoinsBothStatements() {
        assertThat(TenantSessionSql.forTenant("acme", "acme_issuer"))
                .isEqualTo("SET LOCAL ROLE \"role_tenant_acme\"; SET LOCAL search_path TO \"acme_issuer\", public");
    }

    @Test
    void forTenantValidatesBothIdentifiers() {
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSessionSql.forTenant("Acme", "acme_issuer"));
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSessionSql.forTenant("acme", "acme\"_issuer"));
    }

    @Test
    void publicSearchPathHasNoTenantSchema() {
        assertThat(TenantSessionSql.setPublicSearchPath()).isEqualTo("SET LOCAL search_path TO public");
    }

    // EC-01
    @ParameterizedTest
    @ValueSource(strings = {"Acme", "acme\"", "acme'; RESET ROLE; --"})
    void setRoleBuildsNoSqlForAnInvalidSlug(String slug) {
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSessionSql.setRole(slug));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"Acme_issuer", "acme\"_issuer", "1acme", "a.b"})
    void setSearchPathBuildsNoSqlForAnInvalidSchema(String schema) {
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSessionSql.setSearchPath(schema));
    }

    @Test
    void acceptsAFixedSchema() {
        assertThat(TenantSessionSql.requireSchema("cgcom_adapter")).isEqualTo("cgcom_adapter");
    }
}
