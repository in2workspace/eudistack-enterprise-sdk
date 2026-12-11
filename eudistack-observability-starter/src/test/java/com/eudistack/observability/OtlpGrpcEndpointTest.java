package com.eudistack.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** AC-09, EC-10, ES-03: the destination of the collector. */
class OtlpGrpcEndpointTest {

    @ParameterizedTest
    @CsvSource({
        "https://collector.internal, collector.internal, 4317, true",
        "http://collector.internal, collector.internal, 4317, false",
        "https://collector.internal:14317, collector.internal, 14317, true",
        "HTTP://10.0.1.5:4317/, 10.0.1.5, 4317, false",
    })
    void parse_url_resolvesHostPortAndTls(String url, String host, int port, boolean tls) {
        // Act
        OtlpGrpcEndpoint endpoint = OtlpGrpcEndpoint.parse(url);

        // Assert
        assertThat(endpoint).isEqualTo(new OtlpGrpcEndpoint(host, port, tls));
        assertThat(endpoint.target()).isEqualTo(host + ":" + port);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void parse_noVariable_isLocalPlaintext4317(String url) {
        // Act
        OtlpGrpcEndpoint endpoint = OtlpGrpcEndpoint.parse(url);

        // Assert
        assertThat(endpoint.url()).isEqualTo("http://127.0.0.1:4317");
        assertThat(endpoint.tls()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"grpc://collector:4317", "collector.internal:4317", "http://", "https:///path",
        "http://user:secret@[bad"})
    void parse_malformedUrl_failsNamingTheVariableWithoutTheValue(String url) {
        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> OtlpGrpcEndpoint.parse(url))
                .withMessageStartingWith("OTEL_COLLECTOR_GRPC_URL ")
                .withMessageNotContaining("secret");
    }

    @ParameterizedTest
    @CsvSource({"https://c:1, https://c:1", "http://c, http://c:4317"})
    void url_endpoint_isNormalized(String url, String normalized) {
        // Act & Assert
        assertThat(OtlpGrpcEndpoint.parse(url).url()).isEqualTo(normalized);
    }
}
