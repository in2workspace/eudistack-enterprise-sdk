package com.eudistack.tenancy;

import java.util.Optional;
import java.util.function.Predicate;

/**
 * The outcome of reading the tenant of a request, shared by the Servlet and WebFlux filters (EUD-378, assumption
 * S-2).
 *
 * <ul>
 *   <li>A single-tenant service always serves its fixed tenant.</li>
 *   <li>{@code X-Tenant} present: it must be a valid slug and an active tenant, otherwise {@link Kind#NOT_FOUND}.</li>
 *   <li>Without header, the first label of the host is the tenant only if it is a valid slug and an active tenant;
 *       otherwise the request continues without tenant.</li>
 *   <li>Without tenant the request continues; the database rejects any business query of it.</li>
 * </ul>
 *
 * @param kind   what the filter does
 * @param tenant the tenant slug when {@code kind} is {@link Kind#TENANT}
 */
public record TenantResolution(Kind kind, String tenant) {

    public enum Kind {
        /** Continue with this tenant in the context. */
        TENANT,
        /** Continue without tenant. */
        NONE,
        /** Answer 404 with {@link TenantRequestSupport#NOT_FOUND_BODY}. */
        NOT_FOUND
    }

    private static final TenantResolution NONE = new TenantResolution(Kind.NONE, null);
    private static final TenantResolution NOT_FOUND = new TenantResolution(Kind.NOT_FOUND, null);

    /**
     * Resolves the tenant of a request.
     *
     * @param tenancy the properties of the service
     * @param header  the raw {@code X-Tenant} value, or null
     * @param host    the raw host of the request, or null
     * @param active  whether a valid slug is an active tenant; it may throw if the registry cannot be read
     */
    public static TenantResolution resolve(EudistackTenancyProperties tenancy, String header, String host,
                                           Predicate<String> active) {
        if (tenancy.isSingleTenant()) {
            return new TenantResolution(Kind.TENANT, tenancy.getFixedTenant());
        }
        Optional<String> fromHeader = TenantRequestSupport.normalise(header);
        if (fromHeader.isPresent()) {
            String slug = fromHeader.get();
            return TenantSlug.isValid(slug) && active.test(slug)
                    ? new TenantResolution(Kind.TENANT, slug)
                    : NOT_FOUND;
        }
        return TenantRequestSupport.hostLabel(host)
                .filter(TenantSlug::isValid)
                .filter(active)
                .map(slug -> new TenantResolution(Kind.TENANT, slug))
                .orElse(NONE);
    }
}
