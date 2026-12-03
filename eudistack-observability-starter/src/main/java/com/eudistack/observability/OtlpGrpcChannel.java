package com.eudistack.observability;

import java.util.concurrent.TimeUnit;

import io.grpc.ChannelCredentials;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.TlsChannelCredentials;

/**
 * The one gRPC channel to the collector, shared by metrics, traces and logs (design AD-3 and §7): built once as a
 * singleton bean and shut down when the Spring context closes. An {@code https} endpoint uses TLS with the trust store
 * of the JVM; an {@code http} one is plaintext.
 */
public final class OtlpGrpcChannel implements AutoCloseable {

    private static final long SHUTDOWN_SECONDS = 5;

    private final OtlpGrpcEndpoint endpoint;
    private final ManagedChannel channel;

    public OtlpGrpcChannel(OtlpGrpcEndpoint endpoint) {
        this(endpoint, TlsChannelCredentials.create());
    }

    /**
     * Builds the channel with the given TLS credentials, used only when the endpoint is {@code https}.
     *
     * @param tlsCredentials the credentials of a TLS endpoint, such as a private trust anchor
     */
    public OtlpGrpcChannel(OtlpGrpcEndpoint endpoint, ChannelCredentials tlsCredentials) {
        this.endpoint = endpoint;
        ChannelCredentials credentials = endpoint.tls() ? tlsCredentials : InsecureChannelCredentials.create();
        this.channel = Grpc.newChannelBuilderForAddress(endpoint.host(), endpoint.port(), credentials).build();
    }

    public OtlpGrpcEndpoint endpoint() {
        return endpoint;
    }

    public ManagedChannel channel() {
        return channel;
    }

    /** Whether the channel was opened with TLS. */
    public boolean tls() {
        return endpoint.tls();
    }

    @Override
    public void close() {
        channel.shutdown();
        try {
            if (!channel.awaitTermination(SHUTDOWN_SECONDS, TimeUnit.SECONDS)) {
                channel.shutdownNow();
            }
        } catch (InterruptedException e) {
            channel.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
