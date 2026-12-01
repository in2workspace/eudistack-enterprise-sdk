package com.eudistack.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** AC-06, AC-07, EC-08, EC-09, ES-02: the base patterns and the extra ones. */
class PersonalDataMaskTest {

    static final String JWT = "eyJhbGciOiJFUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.c2lnbmF0dXJlLXZhbHVl";

    @AfterEach
    void resetExtraPatterns() {
        PersonalDataMask.extraPatterns(List.of());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "token " + JWT + " end                 | " + JWT,
        "Authorization: Bearer abc.DEF-123_x~  | abc.DEF-123_x~",
        "Authorization: Basic dXNlcjpwYXNz     | dXNlcjpwYXNz",
        "DPoP aGVsbG8td29ybGQ                  | aGVsbG8td29ybGQ",
        "mail juan.perez@example.es sent       | juan.perez",
        "mail juan.perez%40example.es sent     | juan.perez",
        "password=Sup3rS3cret! next            | Sup3rS3cret",
        "client_secret: s3cr3tV4lue            | s3cr3tV4lue",
        "refreshToken=tok_9f8e7d               | tok_9f8e7d",
        "x-api-key=k-998877                    | k-998877",
        "otp=482913                            | 482913",
        "pin: 7391                             | 7391",
        "tx_code=55512                         | 55512",
        "dni 12345678Z ok                      | 12345678Z",
        "nie X1234567L ok                      | X1234567L",
        "colegiado 280012345 ok                | 280012345",
    })
    void apply_basePattern_leavesNoValueNorPrefix(String text, String secret) {
        // Act
        String masked = PersonalDataMask.apply(text.strip());

        // Assert
        assertThat(masked).doesNotContain(secret.strip())
                .doesNotContain(secret.strip().substring(0, Math.min(4, secret.strip().length())))
                .contains(PersonalDataMask.MASK);
    }

    @Test
    void apply_allTheBaseTogether_leavesNoneOfThem() {
        // Arrange
        String line = "jwt=" + JWT + " Authorization: Bearer abc123 Basic dXNlcjpwYXNz mail x@y.es"
                + " password=p4ss secret=s3c token=t0k otp=123456 pin=9876 dni 12345678Z nie Y7654321G col 280012345";

        // Act
        String masked = PersonalDataMask.apply(line);

        // Assert
        for (String value : List.of(JWT, "abc123", "dXNlcjpwYXNz", "x@y.es", "p4ss", "s3c", "t0k", "123456", "9876",
                "12345678Z", "Y7654321G", "280012345")) {
            assertThat(masked).doesNotContain(value);
        }
    }

    @Test
    void apply_schemesAndKeys_keepsTheWordsButNotTheValues() {
        // Act
        String masked = PersonalDataMask.apply(
                "Bearer abc Basic def {\"password\":\"hunter2\",\"user\":\"x%40y.es\"} 'pin': '1234'");

        // Assert
        assertThat(masked).isEqualTo("Bearer *** Basic *** {\"password\":\"***\",\"user\":\"***\"} 'pin': '***'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"mapping=1", "tokens=5", "pinned=true", "spring.application.name=issuer",
        "took 42 ms", "id 12345678", "port 4317", "2026-12-01T10:15:30Z"})
    void apply_noPersonalData_leavesTheTextAsIs(String text) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text)).isEqualTo(text);
    }

    @Test
    void apply_null_isNull() {
        // Act & Assert
        assertThat(PersonalDataMask.apply(null)).isNull();
        assertThat(PersonalDataMask.apply("otp", null)).isNull();
    }

    @ParameterizedTest
    @CsvSource({"otp, 123456", "password, hunter2", "access_token, opaque", "PIN, 1234", "clientSecret, abc"})
    void apply_secretKey_masksTheWholeValue(String key, String value) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(key, value)).isEqualTo(PersonalDataMask.MASK);
    }

    @Test
    void apply_otherKey_masksTheValueAsText() {
        // Act & Assert
        assertThat(PersonalDataMask.apply("user", "x@y.es")).isEqualTo(PersonalDataMask.MASK);
        assertThat(PersonalDataMask.apply("path", "/credentials")).isEqualTo("/credentials");
    }

    @Test
    void apply_extraPattern_masksItAndKeepsTheBase() {
        // Arrange
        new MaskProperties(List.of("EXP-[0-9]{6}")).apply();

        // Act
        String masked = PersonalDataMask.apply("expediente EXP-123456 y correo x@y.es");

        // Assert
        assertThat(masked).isEqualTo("expediente *** y correo ***");
    }

    @Test
    void apply_extraPatternOverTheMaskedText_neverBringsTheOriginalBack() {
        // Arrange: an extra pattern that matches what the base already wrote.
        new MaskProperties(List.of("\\*+", "correo (\\S+)")).apply();

        // Act
        String masked = PersonalDataMask.apply("correo x@y.es");

        // Assert
        assertThat(masked).doesNotContain("x@y.es").doesNotContain("x@");
    }

    @Test
    void maskProperties_invalidPattern_failsNamingThePropertyAndIndex() {
        // Act & Assert
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new MaskProperties(List.of("EXP-[0-9]{6}", "([unclosed")))
                .withMessageStartingWith("eudistack.observability.mask.extra-patterns[1] ");
    }

    @Test
    void maskProperties_blankPattern_fails() {
        // Act & Assert
        assertThatIllegalArgumentException().isThrownBy(() -> new MaskProperties(List.of(" ")))
                .withMessageStartingWith("eudistack.observability.mask.extra-patterns[0] ");
    }

    @Test
    void maskProperties_noPatterns_isEmpty() {
        // Act & Assert
        assertThat(new MaskProperties(null).extraPatterns()).isEmpty();
    }

    @Test
    void maskProperties_api_hasNoPropertyToRemoveABasePattern() {
        // Act & Assert
        assertThat(Arrays.stream(MaskProperties.class.getRecordComponents()).map(c -> c.getName()))
                .containsExactly("extraPatterns");
    }
}
