package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import com.eudistack.tenancy.testing.TenancyProperties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EudistackTenancyPropertiesTest {

    @Test
    void schemaFor_multiTenant_returnsSlugPlusSuffix() {
        // Act
        EudistackTenancyProperties properties = multiTenant("_issuer");

        // Assert
        assertThat(properties.isSingleTenant()).isFalse();
        assertThat(properties.schemaFor("acme")).isEqualTo("acme_issuer");
    }

    @ParameterizedTest
    @ValueSource(strings = {"_issuer", "_business_wallet", "_verifier", "_issuance_portal"})
    void schemaFor_platformSuffix_returnsSlugPlusSuffix(String suffix) {
        // Act & Assert
        assertThat(multiTenant(suffix).schemaFor("sandbox")).isEqualTo("sandbox" + suffix);
    }

    @Test
    void schemaFor_singleTenant_returnsFixedSchema() {
        // Act
        EudistackTenancyProperties properties = singleTenant();

        // Assert
        assertThat(properties.isSingleTenant()).isTrue();
        assertThat(properties.schemaFor("cgcom")).isEqualTo("cgcom_adapter");
    }

    @Test
    void schemaFor_singleTenantOtherSlug_throwsIllegalArgument() {
        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> singleTenant().schemaFor("acme"));
    }

    @Test
    void schemaFor_invalidSlug_throwsIllegalArgument() {
        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> multiTenant("_issuer").schemaFor("ACME"));
    }

    @Test
    void schemaFor_schemaTooLong_throwsIllegalArgument() {
        // Arrange
        String slug = "a".repeat(51);

        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> multiTenant("_issuance_portal").schemaFor(slug));
    }

    @Test
    void validate_noSchemaModel_throwsIllegalState() {
        // Act & Assert
        assertThatIllegalStateException().isThrownBy(() -> new EudistackTenancyProperties(null, null, null, true, null).validate());
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "_Issuer", "_iss-uer", "_"})
    void validate_invalidSuffix_throwsIllegalState(String suffix) {
        // Act & Assert
        assertThatIllegalStateException().isThrownBy(() -> multiTenant(suffix).validate());
    }

    @Test
    void validate_fixedTenantWithoutOverrideOrReverse_throwsIllegalState() {
        // Arrange
        EudistackTenancyProperties onlyFixed = TenancyProperties.singleTenant("cgcom", null);
        EudistackTenancyProperties onlyOverride = TenancyProperties.singleTenant(null, "cgcom_adapter");

        // Act & Assert
        assertThatIllegalStateException().isThrownBy(onlyFixed::validate);
        assertThatIllegalStateException().isThrownBy(onlyOverride::validate);
    }

    @Test
    void validate_invalidFixedTenantOrOverride_throwsIllegalState() {
        // Arrange
        EudistackTenancyProperties badTenant = TenancyProperties.singleTenant("CGCOM", "cgcom_adapter");
        EudistackTenancyProperties badSchema = TenancyProperties.singleTenant("cgcom", "cgcom adapter");

        // Act & Assert
        assertThatIllegalStateException().isThrownBy(badTenant::validate);
        assertThatIllegalStateException().isThrownBy(badSchema::validate);
    }

    @Test
    void filterProperties_default_validateTheRegistryAndExcludeTheOperationalPaths() {
        // Act
        EudistackTenancyProperties properties = multiTenant("_issuer");

        // Assert
        assertThat(properties.validateRegistry()).isTrue();
        assertThat(properties.excludePaths())
                .containsExactly("/health/**", "/info", "/prometheus", "/actuator/**", "/.well-known/**");
        assertThat(properties.schemaSuffix()).isEqualTo("_issuer");
    }

    @Test
    void filterProperties_set_areKept() {
        // Arrange
        List<String> excludePaths = new ArrayList<>(List.of("/public/**"));

        // Act
        EudistackTenancyProperties properties = TenancyProperties.multiTenant("_issuer", false, excludePaths);
        excludePaths.add("/later/**");

        // Assert
        assertThat(properties.validateRegistry()).isFalse();
        assertThat(properties.excludePaths()).containsExactly("/public/**");
    }

    @Test
    void filterProperties_emptyExcludePaths_excludeNothing() {
        // Act
        EudistackTenancyProperties properties = TenancyProperties.multiTenant("_issuer", true, List.of());

        // Assert
        assertThat(properties.excludePaths()).isEmpty();
    }

    @Test
    void excludePaths_any_isUnmodifiable() {
        // Arrange
        EudistackTenancyProperties properties = TenancyProperties.multiTenant("_issuer", true, List.of("/x"));

        // Act & Assert
        assertThatThrownBy(() -> properties.excludePaths().add("/y")).isInstanceOf(UnsupportedOperationException.class);
    }

    static EudistackTenancyProperties multiTenant(String suffix) {
        return TenancyProperties.multiTenant(suffix);
    }

    static EudistackTenancyProperties singleTenant() {
        return TenancyProperties.singleTenant("cgcom", "cgcom_adapter");
    }
}
