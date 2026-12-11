package com.eudistack.observability;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import io.grpc.Metadata;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import io.micrometer.registry.otlp.OtlpMetricsSender;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.metrics.v1.MetricsServiceGrpc;

/**
 * Sends the OTLP metrics batch over the shared gRPC channel: Micrometer's OTLP registry only speaks HTTP, and the
 * collector only accepts gRPC on 4317 (design AD-3). The address of the request is ignored: the channel already
 * points to {@code OTEL_COLLECTOR_GRPC_URL}.
 */
public final class OtlpGrpcMetricsSender implements OtlpMetricsSender {

    private static final long DEADLINE_SECONDS = 5;

    private final OtlpGrpcChannel channel;

    public OtlpGrpcMetricsSender(OtlpGrpcChannel channel) {
        this.channel = channel;
    }

    @Override
    public void send(Request request) throws Exception {
        ExportMetricsServiceRequest export = ExportMetricsServiceRequest.parseFrom(request.getMetricsData());
        MetricsServiceGrpc.MetricsServiceBlockingStub stub = MetricsServiceGrpc.newBlockingStub(channel.channel())
                .withDeadlineAfter(DEADLINE_SECONDS, TimeUnit.SECONDS);
        Metadata metadata = metadata(request.getHeaders());
        if (!metadata.keys().isEmpty()) {
            stub = stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata));
        }
        try {
            stub.export(export);
        } catch (StatusRuntimeException e) {
            // The registry logs the failure locally; the request of the service is not affected (ES-01).
            throw new IllegalStateException("OTLP gRPC metrics export to " + channel.endpoint().target()
                    + " failed: " + e.getStatus().getCode(), e);
        }
    }

    private static Metadata metadata(Map<String, String> headers) {
        Metadata metadata = new Metadata();
        headers.forEach((name, value) -> {
            String key = name.toLowerCase(Locale.ROOT);
            if (key.endsWith(Metadata.BINARY_HEADER_SUFFIX)) {
                throw new IllegalArgumentException("Binary gRPC metadata is not supported: " + name);
            }
            metadata.put(Metadata.Key.of(key, Metadata.ASCII_STRING_MARSHALLER), value);
        });
        return metadata;
    }
}
