package com.eudistack.tenancy;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.util.AntPathMatcher;

/**
 * How the Servlet and WebFlux tenant filters read a request, without depending on either web stack: the paths they
 * do not enter, the label of the host, and the fixed problem documents they answer with, which never repeat the
 * received value.
 */
public final class TenantRequestSupport {

    /** The header the ingress sets with the tenant slug. */
    public static final String HEADER = "X-Tenant";

    public static final String PROBLEM_CONTENT_TYPE = "application/problem+json";

    /** Default {@code eudistack.tenancy.exclude-paths}: operational and discovery endpoints, served without tenant. */
    public static final List<String> DEFAULT_EXCLUDE_PATHS =
            List.of("/health/**", "/info", "/prometheus", "/actuator/**", "/.well-known/**");

    /** 400: the tenant is missing or malformed. The body does not repeat the received value. */
    public static final String BAD_REQUEST_BODY = "{\"type\":\"about:blank\",\"title\":\"Bad Request\","
            + "\"status\":400,\"detail\":\"Missing or invalid tenant\"}";

    /** 404: the tenant does not exist or is not active. The body does not repeat the received value. */
    public static final String NOT_FOUND_BODY =
            "{\"type\":\"about:blank\",\"title\":\"Not Found\",\"status\":404,\"detail\":\"Unknown tenant\"}";

    /** 503: the tenant registry cannot be read, so the tenant cannot be validated. */
    public static final String UNAVAILABLE_BODY = "{\"type\":\"about:blank\",\"title\":\"Service Unavailable\","
            + "\"status\":503,\"detail\":\"The tenant registry is unavailable\"}";

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    private TenantRequestSupport() {
    }

    /**
     * Whether the path (inside the application, without context path) matches one of the excluded patterns. A path
     * that another component could read differently (encoded, with parameters, dot segments or empty segments) is
     * never excluded.
     */
    public static boolean isExcluded(String path, List<String> patterns) {
        if (path == null || path.contains("%") || path.contains(";") || path.contains("\\")
                || path.contains("//") || path.contains("/./") || path.contains("/../")
                || path.endsWith("/.") || path.endsWith("/..")) {
            return false;
        }
        return patterns.stream().anyMatch(pattern -> MATCHER.match(pattern, path));
    }

    /**
     * The value without surrounding whitespace, or empty if there is none. The case is kept: a tenant slug is
     * validated as received, so {@code Acme} is a malformed slug, not {@code acme}.
     */
    public static Optional<String> trimmed(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(raw.trim());
    }

    /**
     * The first label of the host, lower-case and without port, when the host has a subdomain: at least three labels
     * ({@code acme.eudistack.net}), or two when the second is {@code localhost} ({@code acme.localhost}). Empty for
     * an IP address and for a root domain without subdomain ({@code eudistack.net}, {@code localhost}).
     */
    public static Optional<String> hostLabel(String host) {
        // Host names are case-insensitive (RFC 9110 §4.2.3): only the host is lower-cased.
        Optional<String> trimmed = trimmed(host);
        if (trimmed.isEmpty() || trimmed.get().startsWith("[")) {
            return Optional.empty();
        }
        String name = trimmed.get().toLowerCase(Locale.ROOT);
        int colon = name.indexOf(':');
        if (colon >= 0) {
            name = name.substring(0, colon);
        }
        if (name.chars().allMatch(c -> c == '.' || Character.isDigit(c))) {
            return Optional.empty();
        }
        String[] labels = name.split("\\.", -1);
        boolean subdomainOfLocalhost = labels.length == 2 && "localhost".equals(labels[1]);
        if ((labels.length < 3 && !subdomainOfLocalhost) || labels[0].isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(labels[0]);
    }
}
