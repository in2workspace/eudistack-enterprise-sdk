package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.Set;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TenantRequestSupportTest {

    private static final Predicate<String> ACTIVE = Set.of("acme", "sandbox")::contains;

    // EC-12
    @ParameterizedTest
    @ValueSource(strings = {"/health", "/health/readiness", "/health/liveness", "/info", "/prometheus"})
    void operationalPathsAreNotFiltered(String path) {
        assertThat(TenantRequestSupport.isOperationalPath(path)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"/api/credentials", "/healthz", "/health/../api", "/health/%2e%2e/api",
        "/health;x=1", "//health", "/health/./x", "/health\\..\\api", "/health/..", "/info/x"})
    void otherPathsAreFiltered(String path) {
        assertThat(TenantRequestSupport.isOperationalPath(path)).isFalse();
    }

    @Test
    void normalisesTrimmedLowerCase() {
        assertThat(TenantRequestSupport.normalise("  Acme ")).contains("acme");
        assertThat(TenantRequestSupport.normalise(" ")).isEmpty();
        assertThat(TenantRequestSupport.normalise(null)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"acme.eudistack.net", "ACME.eudistack.net", "acme.eudistack.net:8443", "acme.localhost"})
    void hostLabelIsTheFirstLabel(String host) {
        assertThat(TenantRequestSupport.hostLabel(host)).contains("acme");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"localhost", "localhost:8080", "10.0.0.1", "10.0.0.1:80", "[::1]:8080", ".eudistack.net"})
    void noHostLabelForBareNamesAndAddresses(String host) {
        assertThat(TenantRequestSupport.hostLabel(host)).isEmpty();
    }

    // EC-09, EC-10
    @Test
    void headerWins() {
        TenantResolution resolution = TenantResolution.resolve(multiTenant(), "Acme", "sandbox.eudistack.net", ACTIVE);

        assertThat(resolution).isEqualTo(new TenantResolution(TenantResolution.Kind.TENANT, "acme"));
    }

    // EC-09, EC-10
    @Test
    void hostIsUsedWithoutHeader() {
        TenantResolution resolution = TenantResolution.resolve(multiTenant(), null, "sandbox.eudistack.net", ACTIVE);

        assertThat(resolution.tenant()).isEqualTo("sandbox");
    }

    // ES-06
    @ParameterizedTest
    @ValueSource(strings = {"acme\"}", "1acme", "unknown", "acme.b"})
    void aMalformedOrInactiveHeaderIsNotFound(String header) {
        TenantResolution resolution = TenantResolution.resolve(multiTenant(), header, null, ACTIVE);

        assertThat(resolution.kind()).isEqualTo(TenantResolution.Kind.NOT_FOUND);
        assertThat(resolution.tenant()).isNull();
    }

    // EC-11
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"localhost", "api.eudistack.net", "10.0.0.1"})
    void aHostThatIsNotAnActiveTenantLeavesNoTenant(String host) {
        TenantResolution resolution = TenantResolution.resolve(multiTenant(), " ", host, ACTIVE);

        assertThat(resolution.kind()).isEqualTo(TenantResolution.Kind.NONE);
    }

    @Test
    void aSingleTenantServiceAlwaysServesItsTenantWithoutTheRegistry() {
        EudistackTenancyProperties tenancy = EudistackTenancyPropertiesTest.singleTenant();
        Predicate<String> failing = slug -> {
            throw new IllegalStateException("registry not expected");
        };

        TenantResolution resolution = TenantResolution.resolve(tenancy, "acme", "acme.eudistack.net", failing);

        assertThat(resolution.tenant()).isEqualTo("cgcom");
    }

    @Test
    void aRegistryFailurePropagates() {
        Predicate<String> failing = slug -> {
            throw new IllegalStateException("registry down");
        };

        assertThatIllegalStateException()
                .isThrownBy(() -> TenantResolution.resolve(multiTenant(), "acme", null, failing));
    }

    @Test
    void theProblemBodiesNeverCarryTheReceivedValue() {
        assertThat(TenantRequestSupport.NOT_FOUND_BODY).contains("\"status\":404").doesNotContain("%s");
        assertThat(TenantRequestSupport.UNAVAILABLE_BODY).contains("\"status\":503");
    }

    private static EudistackTenancyProperties multiTenant() {
        return EudistackTenancyPropertiesTest.multiTenant("_issuer");
    }
}
