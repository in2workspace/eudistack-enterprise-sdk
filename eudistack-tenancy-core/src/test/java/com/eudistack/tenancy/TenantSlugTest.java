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
    void require_validSlug_returnsIt(String slug) {
        // Act & Assert
        assertThat(TenantSlug.require(slug)).isEqualTo(slug);
        assertThat(TenantSlug.isValid(slug)).isTrue();
    }

    @Test
    void require_longestSlug_returnsItAndRoleFitsPostgres() {
        // Act
        String slug = "a" + "b".repeat(50);

        // Assert
        assertThat(TenantSlug.require(slug)).hasSize(51);
        assertThat(TenantSlug.roleName(slug)).hasSize(63);
    }

    // EC-01
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"Acme", "1acme", "-acme", "acme\"; DROP ROLE x; --", "acme'", "acme.b", "acme b", " acme"})
    void require_invalidSlug_throwsWithoutRepeatingIt(String slug) {
        // Act & Assert
        assertThatIllegalArgumentException()
                .isThrownBy(() -> TenantSlug.require(slug))
                .withMessageNotContaining("DROP");
        assertThat(TenantSlug.isValid(slug)).isFalse();
    }

    // EC-01
    @Test
    void require_slugLongerThan51_throwsIllegalArgument() {
        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSlug.require("a".repeat(52)));
    }

    @Test
    void roleName_validSlug_returnsPrefixedRole() {
        // Act & Assert
        assertThat(TenantSlug.roleName("acme")).isEqualTo("role_tenant_acme");
    }

    // EC-01
    @Test
    void roleName_invalidSlug_throwsIllegalArgument() {
        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> TenantSlug.roleName("ACME"));
    }
}
