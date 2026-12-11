package com.eudistack.tenancy.testing;

import java.util.List;

import com.eudistack.tenancy.EudistackTenancyProperties;

/** The two models of {@code eudistack.tenancy.*}, as the tests of the three modules build them. */
public final class TenancyProperties {

    private TenancyProperties() {
    }

    /** {@code schema-suffix} only, with the default filter properties. */
    public static EudistackTenancyProperties multiTenant(String schemaSuffix) {
        return new EudistackTenancyProperties(schemaSuffix, null, null, true, null);
    }

    /** {@code fixed-tenant} and {@code schema-override}, with the default filter properties. */
    public static EudistackTenancyProperties singleTenant(String fixedTenant, String schemaOverride) {
        return new EudistackTenancyProperties(null, fixedTenant, schemaOverride, true, null);
    }

    /** Multi-tenant with explicit filter properties. */
    public static EudistackTenancyProperties multiTenant(String schemaSuffix, boolean validateRegistry,
                                                         List<String> excludePaths) {
        return new EudistackTenancyProperties(schemaSuffix, null, null, validateRegistry, excludePaths);
    }
}
