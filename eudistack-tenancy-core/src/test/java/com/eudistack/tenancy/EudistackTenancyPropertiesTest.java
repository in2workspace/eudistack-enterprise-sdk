package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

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
        assertThatIllegalStateException().isThrownBy(() -> new EudistackTenancyProperties().validate());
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
        EudistackTenancyProperties onlyFixed = new EudistackTenancyProperties();
        onlyFixed.setFixedTenant("cgcom");
        EudistackTenancyProperties onlyOverride = new EudistackTenancyProperties();
        onlyOverride.setSchemaOverride("cgcom_adapter");

        // Act & Assert
        assertThatIllegalStateException().isThrownBy(onlyFixed::validate);
        assertThatIllegalStateException().isThrownBy(onlyOverride::validate);
    }

    @Test
    void validate_invalidFixedTenantOrOverride_throwsIllegalState() {
        // Arrange
        EudistackTenancyProperties badTenant = singleTenant();
        badTenant.setFixedTenant("CGCOM");
        EudistackTenancyProperties badSchema = singleTenant();
        badSchema.setSchemaOverride("cgcom adapter");

        // Act & Assert
        assertThatIllegalStateException().isThrownBy(badTenant::validate);
        assertThatIllegalStateException().isThrownBy(badSchema::validate);
    }

    @Test
    void filterProperties_default_validateTheRegistryAndExcludeTheOperationalPaths() {
        // Act
        EudistackTenancyProperties properties = multiTenant("_issuer");

        // Assert
        assertThat(properties.isValidateRegistry()).isTrue();
        assertThat(properties.getExcludePaths())
                .containsExactly("/health/**", "/info", "/prometheus", "/actuator/**", "/.well-known/**");
        assertThat(properties.getSchemaSuffix()).isEqualTo("_issuer");
    }

    @Test
    void filterProperties_set_areKept() {
        // Arrange
        EudistackTenancyProperties properties = multiTenant("_issuer");
        properties.setValidateRegistry(false);

        // Act
        properties.setExcludePaths(java.util.List.of("/public/**"));

        // Assert
        assertThat(properties.isValidateRegistry()).isFalse();
        assertThat(properties.getExcludePaths()).containsExactly("/public/**");
        properties.setExcludePaths(null);
        assertThat(properties.getExcludePaths()).isEmpty();
    }

    static EudistackTenancyProperties multiTenant(String suffix) {
        EudistackTenancyProperties properties = new EudistackTenancyProperties();
        properties.setSchemaSuffix(suffix);
        return properties;
    }

    static EudistackTenancyProperties singleTenant() {
        EudistackTenancyProperties properties = new EudistackTenancyProperties();
        properties.setFixedTenant("cgcom");
        properties.setSchemaOverride("cgcom_adapter");
        return properties;
    }
}
