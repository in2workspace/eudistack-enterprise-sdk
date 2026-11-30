package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EudistackTenancyPropertiesTest {

    @Test
    void multiTenantSchemaIsSlugPlusSuffix() {
        EudistackTenancyProperties properties = multiTenant("_issuer");

        assertThat(properties.isSingleTenant()).isFalse();
        assertThat(properties.schemaFor("acme")).isEqualTo("acme_issuer");
    }

    @ParameterizedTest
    @ValueSource(strings = {"_issuer", "_business_wallet", "_verifier", "_issuance_portal"})
    void acceptsThePlatformSuffixes(String suffix) {
        assertThat(multiTenant(suffix).schemaFor("sandbox")).isEqualTo("sandbox" + suffix);
    }

    @Test
    void singleTenantAlwaysUsesTheFixedSchema() {
        EudistackTenancyProperties properties = singleTenant();

        assertThat(properties.isSingleTenant()).isTrue();
        assertThat(properties.schemaFor("cgcom")).isEqualTo("cgcom_adapter");
    }

    @Test
    void singleTenantRejectsAnotherTenant() {
        assertThatIllegalArgumentException().isThrownBy(() -> singleTenant().schemaFor("acme"));
    }

    @Test
    void schemaForRejectsAnInvalidSlug() {
        assertThatIllegalArgumentException().isThrownBy(() -> multiTenant("_issuer").schemaFor("ACME"));
    }

    @Test
    void schemaForRejectsASchemaLongerThanPostgresAllows() {
        String slug = "a".repeat(51);

        assertThatIllegalArgumentException().isThrownBy(() -> multiTenant("_issuance_portal").schemaFor(slug));
    }

    @Test
    void requiresASchemaModel() {
        assertThatIllegalStateException().isThrownBy(() -> new EudistackTenancyProperties().validate());
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "_Issuer", "_iss-uer", "_"})
    void rejectsAnInvalidSuffix(String suffix) {
        assertThatIllegalStateException().isThrownBy(() -> multiTenant(suffix).validate());
    }

    @Test
    void fixedTenantAndOverrideGoTogether() {
        EudistackTenancyProperties onlyFixed = new EudistackTenancyProperties();
        onlyFixed.setFixedTenant("cgcom");
        EudistackTenancyProperties onlyOverride = new EudistackTenancyProperties();
        onlyOverride.setSchemaOverride("cgcom_adapter");

        assertThatIllegalStateException().isThrownBy(onlyFixed::validate);
        assertThatIllegalStateException().isThrownBy(onlyOverride::validate);
    }

    @Test
    void rejectsAnInvalidFixedTenantOrOverride() {
        EudistackTenancyProperties badTenant = singleTenant();
        badTenant.setFixedTenant("CGCOM");
        EudistackTenancyProperties badSchema = singleTenant();
        badSchema.setSchemaOverride("cgcom adapter");

        assertThatIllegalStateException().isThrownBy(badTenant::validate);
        assertThatIllegalStateException().isThrownBy(badSchema::validate);
    }

    @Test
    void keepsTheFilterOrder() {
        EudistackTenancyProperties properties = multiTenant("_issuer");
        properties.setFilterOrder(-200);

        assertThat(properties.getFilterOrder()).isEqualTo(-200);
        assertThat(properties.getSchemaSuffix()).isEqualTo("_issuer");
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
