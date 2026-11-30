package com.eudistack.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TenantRequestSupportTest {

    private static final Predicate<String> ACTIVE = Set.of("acme", "sandbox", "cgcom")::contains;
    private static final TenantResolver RESOLVER = new TenantResolver(ACTIVE);

    // EC-12
    @ParameterizedTest
    @ValueSource(strings = {"/health", "/health/readiness", "/info", "/prometheus", "/actuator/health",
        "/actuator", "/.well-known/openid-configuration", "/.well-known/jwks.json"})
    void isExcluded_defaultExcludedPath_returnsTrue(String path) {
        assertThat(TenantRequestSupport.isExcluded(path, TenantRequestSupport.DEFAULT_EXCLUDE_PATHS)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"/api/credentials", "/healthz", "/health/../api", "/health/%2e%2e/api",
        "/health;x=1", "//health", "/health/./x", "/health\\..\\api", "/health/..", "/info/x", "/well-known/x"})
    void isExcluded_otherOrAmbiguousPath_returnsFalse(String path) {
        assertThat(TenantRequestSupport.isExcluded(path, TenantRequestSupport.DEFAULT_EXCLUDE_PATHS)).isFalse();
    }

    @Test
    void isExcluded_customList_usesOnlyThatList() {
        assertThat(TenantRequestSupport.isExcluded("/public/x", List.of("/public/**"))).isTrue();
        assertThat(TenantRequestSupport.isExcluded("/health", List.of("/public/**"))).isFalse();
    }

    @Test
    void trimmed_paddedMixedCase_returnsTrimmedKeepingTheCase() {
        assertThat(TenantRequestSupport.trimmed("  Acme ")).contains("Acme");
        assertThat(TenantRequestSupport.trimmed(" ")).isEmpty();
        assertThat(TenantRequestSupport.trimmed(null)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"acme.eudistack.net", "ACME.eudistack.net", "acme.eudistack.net:8443", "acme.localhost",
        "acme.localhost:4200", "acme.issuer.stg.eudistack.net"})
    void hostLabel_hostWithSubdomain_returnsFirstLabel(String host) {
        assertThat(TenantRequestSupport.hostLabel(host)).contains("acme");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"localhost", "localhost:8080", "eudistack.net", "eudistack.net:443", "10.0.0.1",
        "10.0.0.1:80", "[::1]:8080", ".eudistack.net", "..x"})
    void hostLabel_rootDomainOrAddress_returnsEmpty(String host) {
        assertThat(TenantRequestSupport.hostLabel(host)).isEmpty();
    }

    // EC-09, EC-10
    @Test
    void resolve_headerAndHost_usesTheHeader() {
        TenantResolution resolution = RESOLVER.resolve(multiTenant(), " acme ", "sandbox.eudistack.net");

        assertThat(resolution).isEqualTo(new TenantResolution("acme", TenantResolution.OK));
        assertThat(resolution.isResolved()).isTrue();
    }

    // EC-09, EC-10
    @Test
    void resolve_noHeader_usesTheHostSubdomain() {
        assertThat(RESOLVER.resolve(multiTenant(), null, "sandbox.eudistack.net").slug()).isEqualTo("sandbox");
    }

    // ES-06
    @ParameterizedTest
    @ValueSource(strings = {"acme\"}", "1acme", "acme.b", "<script>", "Acme", "ACME"})
    void resolve_malformedHeader_returnsBadRequest(String header) {
        TenantResolution resolution = RESOLVER.resolve(multiTenant(), header, "sandbox.eudistack.net");

        assertThat(resolution).isEqualTo(new TenantResolution(null, TenantResolution.BAD_REQUEST));
    }

    // ES-06
    @Test
    void resolve_upperCaseHost_isLowerCasedBecauseHostNamesAreCaseInsensitive() {
        assertThat(RESOLVER.resolve(multiTenant(), null, "SANDBOX.eudistack.net").slug()).isEqualTo("sandbox");
    }

    @Test
    void resolve_malformedHostLabel_returnsBadRequest() {
        assertThat(RESOLVER.resolve(multiTenant(), null, "1acme.eudistack.net").status())
                .isEqualTo(TenantResolution.BAD_REQUEST);
    }

    // EC-11
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"localhost", "eudistack.net", "10.0.0.1"})
    void resolve_noHeaderNorSubdomain_returnsBadRequest(String host) {
        assertThat(RESOLVER.resolve(multiTenant(), " ", host).status()).isEqualTo(TenantResolution.BAD_REQUEST);
    }

    // ES-07
    @ParameterizedTest
    @ValueSource(strings = {"unknown", "api"})
    void resolve_wellFormedButNotActive_returnsNotFound(String slug) {
        assertThat(RESOLVER.resolve(multiTenant(), slug, null).status()).isEqualTo(TenantResolution.NOT_FOUND);
        assertThat(RESOLVER.resolve(multiTenant(), null, slug + ".eudistack.net").status())
                .isEqualTo(TenantResolution.NOT_FOUND);
    }

    @Test
    void resolve_validateRegistryOff_doesNotReadTheRegistry() {
        AtomicInteger reads = new AtomicInteger();
        TenantResolver resolver = new TenantResolver(slug -> {
            reads.incrementAndGet();
            return false;
        });
        EudistackTenancyProperties tenancy = multiTenant();
        tenancy.setValidateRegistry(false);

        assertThat(resolver.resolve(tenancy, "unknown", null)).isEqualTo(new TenantResolution("unknown", 200));
        assertThat(reads).hasValue(0);
    }

    @Test
    void resolve_singleTenant_usesTheFixedTenantAndValidatesIt() {
        EudistackTenancyProperties tenancy = EudistackTenancyPropertiesTest.singleTenant();

        assertThat(RESOLVER.resolve(tenancy, "acme", "acme.eudistack.net").slug()).isEqualTo("cgcom");
        assertThat(new TenantResolver(slug -> false).resolve(tenancy, "acme", null).status())
                .isEqualTo(TenantResolution.NOT_FOUND);
    }

    @Test
    void resolve_malformedSlug_doesNotReadTheRegistry() {
        TenantResolver failing = new TenantResolver(slug -> {
            throw new IllegalStateException("registry not expected");
        });

        assertThat(failing.resolve(multiTenant(), "Bad\"", null).status()).isEqualTo(TenantResolution.BAD_REQUEST);
    }

    @Test
    void resolve_registryFails_propagates() {
        TenantResolver failing = new TenantResolver(slug -> {
            throw new IllegalStateException("registry down");
        });

        assertThatIllegalStateException().isThrownBy(() -> failing.resolve(multiTenant(), "acme", null));
    }

    @Test
    void problemBodies_constant_neverCarryTheReceivedValue() {
        assertThat(TenantRequestSupport.BAD_REQUEST_BODY).contains("\"status\":400").doesNotContain("%s");
        assertThat(TenantRequestSupport.NOT_FOUND_BODY).contains("\"status\":404").doesNotContain("%s");
        assertThat(TenantRequestSupport.UNAVAILABLE_BODY).contains("\"status\":503");
    }

    private static EudistackTenancyProperties multiTenant() {
        return EudistackTenancyPropertiesTest.multiTenant("_issuer");
    }
}
