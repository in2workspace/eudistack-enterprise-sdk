package com.eudistack.observability;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * The address of the OTLP collector, read from {@value #VARIABLE} (design AD-3): {@code https} means TLS, a URL
 * without a port goes to {@value #DEFAULT_PORT}, and without the variable the collector is
 * {@value #DEFAULT_URL}. The three signals use this one destination.
 *
 * @param host the collector host
 * @param port the collector gRPC port
 * @param tls  whether the channel uses TLS
 */
public record OtlpGrpcEndpoint(String host, int port, boolean tls) {

    /** The variable with the collector URL. */
    public static final String VARIABLE = "OTEL_COLLECTOR_GRPC_URL";

    /** The collector when the variable is not set: the sidecar of the task. */
    public static final String DEFAULT_URL = "http://127.0.0.1:4317";

    /** The OTLP gRPC port. */
    public static final int DEFAULT_PORT = 4317;

    /**
     * Parses the collector URL; a {@code null} or blank value is {@value #DEFAULT_URL}.
     *
     * @throws IllegalArgumentException naming {@value #VARIABLE} if the URL has no host or a scheme other than
     *                                  {@code http} and {@code https}
     */
    public static OtlpGrpcEndpoint parse(String url) {
        String value = url == null || url.isBlank() ? DEFAULT_URL : url.strip();
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            throw invalid("is not a URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw invalid("must use the http or https scheme");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw invalid("has no host");
        }
        int port = uri.getPort() == -1 ? DEFAULT_PORT : uri.getPort();
        return new OtlpGrpcEndpoint(uri.getHost(), port, "https".equals(scheme));
    }

    /** The gRPC target, {@code host:port}. */
    public String target() {
        return host + ":" + port;
    }

    /** The normalized URL, with scheme and port. */
    public String url() {
        return (tls ? "https" : "http") + "://" + target();
    }

    private static IllegalArgumentException invalid(String reason) {
        // The value is not echoed: a URL may carry credentials in its user info.
        return new IllegalArgumentException(VARIABLE + " " + reason);
    }
}
