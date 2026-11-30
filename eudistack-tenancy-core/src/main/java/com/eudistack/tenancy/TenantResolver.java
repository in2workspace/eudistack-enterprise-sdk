package com.eudistack.tenancy;

import java.util.Optional;
import java.util.function.Predicate;

/**
 * The single rule both tenant filters apply to a request that is not on an excluded path (design 1.3, §5.2).
 *
 * <ol>
 *   <li>The slug comes, in this order, from {@code eudistack.tenancy.fixed-tenant}, from {@code X-Tenant}, or from
 *       the first label of the host when it is not an IP address nor a root domain without subdomain. Without slug:
 *       {@code 400}.</li>
 *   <li>A slug that does not match {@link TenantSlug#PATTERN}, as received (only the host label is lower-cased):
 *       {@code 400}.</li>
 *   <li>With {@code eudistack.tenancy.validate-registry=true} (the default), a slug that does not exist or is not
 *       active in {@code public.tenant_registry}: {@code 404}.</li>
 * </ol>
 *
 * <p>The registry lookup is given to the constructor; if it throws (the registry cannot be read) the exception
 * propagates and the filter answers {@code 503}.
 */
public final class TenantResolver {

    private final Predicate<String> activeTenant;

    /**
     * @param activeTenant whether a valid slug is an active tenant of {@code public.tenant_registry}; only called
     *                     when {@code validate-registry} is true
     */
    public TenantResolver(Predicate<String> activeTenant) {
        this.activeTenant = activeTenant;
    }

    /**
     * Resolves the tenant of a request.
     *
     * @param properties   the properties of the service
     * @param tenantHeader the raw {@code X-Tenant} value, or null
     * @param host         the raw host of the request, or null
     */
    public TenantResolution resolve(EudistackTenancyProperties properties, String tenantHeader, String host) {
        Optional<String> candidate = TenantRequestSupport.trimmed(properties.getFixedTenant())
                .or(() -> TenantRequestSupport.trimmed(tenantHeader))
                .or(() -> TenantRequestSupport.hostLabel(host));
        if (candidate.isEmpty() || !TenantSlug.isValid(candidate.get())) {
            return TenantResolution.rejected(TenantResolution.BAD_REQUEST);
        }
        String slug = candidate.get();
        if (properties.isValidateRegistry() && !activeTenant.test(slug)) {
            return TenantResolution.rejected(TenantResolution.NOT_FOUND);
        }
        return TenantResolution.tenant(slug);
    }
}
