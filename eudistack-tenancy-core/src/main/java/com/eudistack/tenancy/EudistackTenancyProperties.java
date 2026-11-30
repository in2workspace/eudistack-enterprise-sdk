package com.eudistack.tenancy;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code eudistack.tenancy.*}. A multi-tenant service sets {@code schema-suffix} ({@code _issuer},
 * {@code _business_wallet}, {@code _verifier}, {@code _issuance_portal}). A single-tenant service sets
 * {@code fixed-tenant} and {@code schema-override} together (for example {@code cgcom} and {@code cgcom_adapter}).
 */
@ConfigurationProperties(prefix = "eudistack.tenancy")
public class EudistackTenancyProperties {

    private static final Pattern SUFFIX_PATTERN = Pattern.compile("^_[a-z0-9_]{1,40}$");

    /** Suffix of the schema of each tenant: the schema is {@code <slug><suffix>}. */
    private String schemaSuffix;

    /** The only tenant of a single-tenant service. Requires {@code schema-override}. */
    private String fixedTenant;

    /** The only schema of a single-tenant service. Requires {@code fixed-tenant}. */
    private String schemaOverride;

    /** Whether the tenant filters check that the slug exists and is active in {@code public.tenant_registry}. */
    private boolean validateRegistry = true;

    /** Ant-style paths the tenant filters do not enter: they are served without tenant. */
    private List<String> excludePaths = new ArrayList<>(TenantRequestSupport.DEFAULT_EXCLUDE_PATHS);

    public String getSchemaSuffix() {
        return schemaSuffix;
    }

    public void setSchemaSuffix(String schemaSuffix) {
        this.schemaSuffix = schemaSuffix;
    }

    public String getFixedTenant() {
        return fixedTenant;
    }

    public void setFixedTenant(String fixedTenant) {
        this.fixedTenant = fixedTenant;
    }

    public String getSchemaOverride() {
        return schemaOverride;
    }

    public void setSchemaOverride(String schemaOverride) {
        this.schemaOverride = schemaOverride;
    }

    public boolean isValidateRegistry() {
        return validateRegistry;
    }

    public void setValidateRegistry(boolean validateRegistry) {
        this.validateRegistry = validateRegistry;
    }

    public List<String> getExcludePaths() {
        return excludePaths;
    }

    public void setExcludePaths(List<String> excludePaths) {
        this.excludePaths = excludePaths == null ? new ArrayList<>() : new ArrayList<>(excludePaths);
    }

    /** Whether the service has a single tenant and a fixed schema. */
    public boolean isSingleTenant() {
        return hasText(schemaOverride);
    }

    /**
     * The schema of a tenant in this service.
     *
     * @throws IllegalArgumentException if the slug is invalid, or is not the fixed tenant of a single-tenant service
     * @throws IllegalStateException    if the properties are not valid
     */
    public String schemaFor(String slug) {
        TenantSlug.require(slug);
        validate();
        if (isSingleTenant()) {
            if (!slug.equals(fixedTenant)) {
                throw new IllegalArgumentException("This service only serves its fixed tenant");
            }
            return schemaOverride;
        }
        return TenantSessionSql.requireSchema(slug + schemaSuffix);
    }

    /**
     * Checks that the properties describe one of the two models.
     *
     * @throws IllegalStateException if they do not
     */
    public void validate() {
        boolean hasFixed = hasText(fixedTenant);
        boolean hasOverride = hasText(schemaOverride);
        if (hasFixed != hasOverride) {
            throw new IllegalStateException(
                    "eudistack.tenancy.fixed-tenant and eudistack.tenancy.schema-override go together");
        }
        if (hasOverride) {
            if (!TenantSlug.isValid(fixedTenant)) {
                throw new IllegalStateException("eudistack.tenancy.fixed-tenant is not a valid tenant slug");
            }
            if (!TenantSessionSql.SCHEMA_PATTERN.matcher(schemaOverride).matches()) {
                throw new IllegalStateException("eudistack.tenancy.schema-override is not a valid schema name");
            }
            return;
        }
        if (!hasText(schemaSuffix)) {
            throw new IllegalStateException(
                    "Set eudistack.tenancy.schema-suffix, or fixed-tenant and schema-override for a single tenant");
        }
        if (!SUFFIX_PATTERN.matcher(schemaSuffix).matches()) {
            throw new IllegalStateException("eudistack.tenancy.schema-suffix must match " + SUFFIX_PATTERN.pattern());
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
