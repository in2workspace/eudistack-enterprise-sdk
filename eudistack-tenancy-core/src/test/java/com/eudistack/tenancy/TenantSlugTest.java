package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TenantSlugTest {

    @ParameterizedTest
    @ValueSource(strings = {"a", "acme", "acme-1", "acme_2", "sandbox", "cgcom"})
    void acceptsValidSlugs(String slug) {
        assertThat(TenantSlug.require(slug)).isEqualTo(slug);
        assertThat(TenantSlug.isValid(slug)).isTrue();
    }

    @Test
    void acceptsTheLongestSlug() {
        String slug = "a" + "b".repeat(50);

        assertThat(TenantSlug.require(slug)).hasSize(51);
        assertThat(TenantSlug.roleName(slug)).hasSize(63);
    }

    // EC-01
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"Acme", "1acme", "-acme", "acme\"; DROP ROLE x; --", "acme'", "acme.b", "acme b", " acme"})
    void rejectsInvalidSlugsWithoutRepeatingThem(String slug) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> TenantSlug.require(slug))
                .withMessageNotContaining("DROP");
        assertThat(TenantSlug.isValid(slug)).isFalse();
    }

    // EC-01
    @Test
    void rejectsASlugLongerThan51Characters() {
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSlug.require("a".repeat(52)));
    }

    @Test
    void roleNameIsPrefixed() {
        assertThat(TenantSlug.roleName("acme")).isEqualTo("role_tenant_acme");
    }

    // EC-01
    @Test
    void roleNameRejectsInvalidSlugs() {
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSlug.roleName("ACME"));
    }
}
