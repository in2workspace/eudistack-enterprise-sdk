package com.eudistack.tenancy;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * How the Servlet and WebFlux tenant filters read a request, without depending on either web stack
 * (EUD-378, assumption S-2): {@code X-Tenant} first, otherwise the first label of the host; operational paths are not
 * filtered; a rejected tenant is answered with a fixed problem document that never repeats the received value.
 */
public final class TenantRequestSupport {

    /** The header the ingress sets with the tenant slug. */
    public static final String HEADER = "X-Tenant";

    public static final String PROBLEM_CONTENT_TYPE = "application/problem+json";

    /** 404: the tenant is malformed or not active. The body does not repeat the received value. */
    public static final String NOT_FOUND_BODY =
            "{\"type\":\"about:blank\",\"title\":\"Not Found\",\"status\":404,\"detail\":\"Unknown tenant\"}";

    /** 503: the tenant registry cannot be read, so the tenant cannot be validated. */
    public static final String UNAVAILABLE_BODY = "{\"type\":\"about:blank\",\"title\":\"Service Unavailable\","
            + "\"status\":503,\"detail\":\"The tenant registry is unavailable\"}";

    private static final Set<String> OPERATIONAL = Set.of("/health", "/info", "/prometheus");

    private TenantRequestSupport() {
    }

    /**
     * Whether the path (inside the application, without context path) is an operational endpoint that is served
     * without tenant: {@code /health}, {@code /health/**}, {@code /info} and {@code /prometheus}. A path that could be
     * read differently by another component (encoded, with parameters, dot segments or empty segments) is not.
     */
    public static boolean isOperationalPath(String path) {
        if (path == null || path.contains("%") || path.contains(";") || path.contains("\\")
                || path.contains("//") || path.contains("/./") || path.contains("/../")
                || path.endsWith("/.") || path.endsWith("/..")) {
            return false;
        }
        return OPERATIONAL.contains(path) || path.startsWith("/health/");
    }

    /** The trimmed, lower-case value, or empty if there is none. */
    public static Optional<String> normalise(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(raw.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * The first label of a host name with at least two labels, lower-case, without port. Empty for a bare name such
     * as {@code localhost} and for an IP address.
     */
    public static Optional<String> hostLabel(String host) {
        Optional<String> normalised = normalise(host);
        if (normalised.isEmpty()) {
            return Optional.empty();
        }
        String name = normalised.get();
        if (name.startsWith("[")) {
            return Optional.empty();
        }
        int colon = name.indexOf(':');
        if (colon >= 0) {
            name = name.substring(0, colon);
        }
        int dot = name.indexOf('.');
        if (dot <= 0 || name.chars().allMatch(c -> c == '.' || Character.isDigit(c))) {
            return Optional.empty();
        }
        return Optional.of(name.substring(0, dot));
    }
}
