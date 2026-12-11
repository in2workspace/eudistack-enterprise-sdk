package com.eudistack.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** AC-06, AC-07, EC-08, EC-09, ES-02, NFR-2: the base patterns, the extra ones and their bounded cost. */
class PersonalDataMaskTest {

    /* A raw "&key=" or " key=" inside a password: the shape the rule cannot tell from the next parameter. */
    private static final Pattern RAW_NEXT_KEY = Pattern.compile("[&\\s][\\w.-]{1,64}\\s{0,8}[:=]");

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
        "mailto:ana.ruiz@example.es            | ana.ruiz",
        "mail " + LONG_LOCAL_PART + "@example.es | " + LONG_LOCAL_PART,
        "com.example.service.config.client.datasource.primary.password=Sup3r | Sup3r",
        "password=Sup3rS3cret! next            | Sup3rS3cret",
        "client_secret: s3cr3tV4lue            | s3cr3tV4lue",
        "refreshToken=tok_9f8e7d               | tok_9f8e7d",
        "x-api-key=k-998877                    | k-998877",
        "otp=482913                            | 482913",
        "pin: 7391                             | 7391",
        "tx_code=55512                         | 55512",
        "pre-authorized_code=SplxlOBeZQQYbYS6  | SplxlOBeZQQYbYS6",
        "authorization_code=Qcb0Orv1zh30vL1M   | Qcb0Orv1zh30vL1M",
        "code_verifier=dBjftJeZ4CVPmB92K27uhb  | dBjftJeZ4CVPmB92K27uhb",
        "c_nonce: tZignsnFbpM8                 | tZignsnFbpM8",
        "Cookie: SESSION=Zm9vYmFyYmF6          | Zm9vYmFyYmF6",
        "sessionId=9a8b7c6d5e                  | 9a8b7c6d5e",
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
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "secret=\"a\\\"bcdef\" end           | bcdef",
        "{\"password\":\"ab\\\"cd\"}           | cd\"",
        "password=ab cd                       | cd",
        "password=ab;cd                       | cd",
        "{\\\"password\\\":\\\"esc\\\"}    | esc",
        "password%3Dabc                       | abc",
        "password%3aabc                       | abc",
    })
    void apply_awkwardKeyedValue_leavesNothingOfIt(String text, String residue) {
        // Act
        String masked = PersonalDataMask.apply(text.strip());

        // Assert
        assertThat(masked).doesNotContain(residue.strip()).contains(PersonalDataMask.MASK);
    }

    @Test
    void apply_unquotedValue_stopsAtTheNextKey() {
        // Act & Assert
        assertThat(PersonalDataMask.apply("password=ab cd user=42 status: ok"))
                .isEqualTo("password=*** user=42 status: ok");
    }

    // Longer than the 64 characters of RFC 5321: masked whole, not only its last 64 characters.
    static final String LONG_LOCAL_PART = "a1b2c3d4e5a1b2c3d4e5a1b2c3d4e5a1b2c3d4e5a1b2c3d4e5a1b2c3d4e5a1b2c3d4e5a1b2c3d4e5";

    /* Openings that close only at the end of the text, followed by text that does not end a value. */
    private static String closedAtTheEnd(String opening, int size) {
        int count = size / (opening.length() + 1);
        return opening.repeat(count) + "}".repeat(count) + "x";
    }

    static Stream<Arguments> hostileTexts() {
        int size = 64 * 1024;
        return Stream.of(
                Arguments.of("letters", "a".repeat(size)),
                Arguments.of("dotted labels", "a.".repeat(size / 2)),
                Arguments.of("hyphenated words", "ab-".repeat(size / 3)),
                Arguments.of("e-mail with endless labels", "a@" + "a.".repeat(size / 2)),
                Arguments.of("e-mail with endless hyphens", "x@" + "a-".repeat(size / 2)),
                Arguments.of("escaped quotes after a key", "password=" + "\\\"".repeat(size / 2)),
                Arguments.of("quoted value of escapes", "password=\"" + "\\a".repeat(size / 2)),
                Arguments.of("value followed by spaces", "password=a" + " ".repeat(size)),
                Arguments.of("key followed by spaces", "password" + " ".repeat(size) + "x"),
                Arguments.of("endless JWT", "eyJ" + ".a".repeat(size / 2)),
                Arguments.of("digits", "1".repeat(size)),
                Arguments.of("scheme followed by spaces", "Bearer" + " ".repeat(size)),
                // A JWT start at every eyJ of one run, many keys with unquoted values, and the cut inside a value.
                Arguments.of("JWT starts in one run", "eyJ-".repeat(16_384)),
                Arguments.of("JWT starts in one run, under the cut", "eyJ-".repeat(16_000)),
                Arguments.of("JWT starts after a hyphen", "-eyJa".repeat(size / 5)),
                Arguments.of("schemes one after another", "Bearer ".repeat(size / 7)),
                Arguments.of("unquoted values and keys", "password=a b=".repeat(size / 13)),
                Arguments.of("unquoted values and short keys", "token=1 x=".repeat(size / 10)),
                Arguments.of("unclosed structures", "password=[".repeat(size / 10)),
                Arguments.of("unclosed quotes", "password=\"".repeat(size / 10)),
                Arguments.of("unclosed escaped quotes", "password=\\\"".repeat(size / 11)),
                Arguments.of("secret keys in one run", "pwd-".repeat(size / 4)),
                Arguments.of("NIE starts in one run", "X-1234567-".repeat(size / 10)),
                Arguments.of("SD-JWT of many disclosures", "eyJ.a" + "~a.".repeat(size / 3)),
                Arguments.of("SD-JWT starts in one run", "eyJ.a~".repeat(size / 6)),
                Arguments.of("longer than the limit, one word", "a".repeat(size + 4_096)),
                // A long run of key or e-mail characters, which cost hundreds of milliseconds.
                Arguments.of("word characters with underscores", "a_".repeat(size / 2)),
                Arguments.of("percent signs in a local part", "a%".repeat(size / 2)),
                Arguments.of("secret words without a separator", "password".repeat(size / 8)),
                Arguments.of("e-mail starts in one run", "a.a@".repeat(size / 4)),
                // The e-mail scan starts at every '@' and "%40".
                Arguments.of("encoded at signs in one run", "a%40".repeat(size / 4)),
                Arguments.of("encoded at signs before labels", "%40a.".repeat(size / 5)),
                Arguments.of("at signs one after another", "a@".repeat(size / 2)),
                Arguments.of("encoded quotes after a key", "pre-authorized_code%22%3A%22".repeat(size / 30)),
                // An encoded value with quotes that do not end it, and escaped quotes.
                Arguments.of("encoded quotes inside a value", "%22password%22%3A%22" + "a%22b".repeat(size / 5)),
                Arguments.of("encoded escaped quotes", "%22password%22%3A%22" + "%5C%22".repeat(size / 6)),
                // Runs of ',' '}' ']' and quotes that do not end a value.
                Arguments.of("commas inside unquoted values", "password=a,".repeat(size / 11)),
                Arguments.of("closing runs inside a value", "password=" + ",}]".repeat(size / 3)),
                Arguments.of("quotes that do not end a value", "password=\"a\"b".repeat(size / 14)),
                Arguments.of("structures that do not end a value", "password={a}b".repeat(size / 13)),
                Arguments.of("encoded keys with a space", "%22password%22%3A%22 ".repeat(size / 21)),
                Arguments.of("cookies", "Cookie: a=b; ".repeat(size / 13)),
                // Structures, and quotes, that do not end a value and close far away: not walked again.
                Arguments.of("open structures closed at the end", closedAtTheEnd("pin={ k=", size)),
                Arguments.of("open lists closed at the end", closedAtTheEnd("pin=[ k=", size)),
                Arguments.of("open structures of a password", closedAtTheEnd("password={ k=", size)),
                Arguments.of("open structures before a tab", closedAtTheEnd("pin={\tk=", size)),
                Arguments.of("open structures before a key", closedAtTheEnd("pin={&k=", size)),
                Arguments.of("quotes that close after a space", "password=\"a\" b ".repeat(size / 16)));
    }

    // An address right after another one, or with "%40" inside its local part.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "ab%40cd@x.com                 | ***",
        "a%40b.com%2Cc%40d.com         | ******",
        "mail=a@b.es%0Ac@d.es          | mail=******",
        "a@b.es.c@d.es                 | ******",
        "to a@b.co, c@d.org            | to ***, ***",
        "x@y.com9                      | ***9",
        "user@localhost ok             | user@localhost ok",
    })
    void apply_emailsTogetherOrEncoded_masksEachOne(String text, String expected) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text.strip())).isEqualTo(expected.strip());
    }

    // SEC-23: the pre-authorized code never goes to a log, also inside a URL-encoded offer.
    @Test
    void apply_preAuthorizedCodeInAnEncodedCredentialOffer_isMasked() {
        // Arrange
        String offer = "openid-credential-offer://?credential_offer=%7B%22credential_issuer%22%3A%22https%3A%2F%2F"
                + "issuer.example%22%2C%22grants%22%3A%7B%22urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3A"
                + "pre-authorized_code%22%3A%7B%22pre-authorized_code%22%3A%22SplxlOBeZQQYbYS6WxSbIA%22%7D%7D%7D";

        // Act
        String masked = PersonalDataMask.apply(offer);

        // Assert
        assertThat(masked).doesNotContain("SplxlOBeZQQYbYS6WxSbIA").doesNotContain("Splx")
                .startsWith("openid-credential-offer://?credential_offer=%7B%22credential_issuer%22");
    }

    // A value that only opens with an encoded quote, or whose encoded quote is not the end, is masked whole: it was
    // cut at the first encoded quote of either kind and its end went out in clear.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "GET /login?password=%22it%27s-secret%22                | GET /login?password=***",
        "GET /login?user=juan&password=%27abc%27def&x=1        | GET /login?user=juan&password=***&x=1",
        "GET /login?pin=%221%222345                             | GET /login?pin=***",
        "password%3D%22a%5C%22bc%22                             | password%3D***",
        "password%3D%27abc%22def%27                             | password%3D***",
        "token=%22abc%22def                                     | token=***",
        "%7B%22password%22%3A%22it%27s%22%7D                    | %7B%22password%22%3A%22***%22%7D",
        "%7B%22password%22%3A%22a%5C%22b%22%7D                  | %7B%22password%22%3A%22***%22%7D",
        "%7B%22password%22%3A%22abc%22def                       | %7B%22password%22%3A%22***",
        "%7B%22password%22%3A%22abc%22def%22%2C%22x%22%3A1%7D   | %7B%22password%22%3A%22***%22%2C%22x%22%3A1%7D",
        "%22password%22%3A%22my pass%22                          | %22password%22%3A%22***%22",
        "%22password%22%3A%22a%5c%22b%22%7D                      | %22password%22%3A%22***%22%7D",
        "%22password%22%3A%22a%5C%5C%22%2C%22x%22%3A1            | %22password%22%3A%22***%22%2C%22x%22%3A1",
        "%22password%22%3A%27abc%27%7D                           | %22password%22%3A%27***%27%7D",
    })
    void apply_valueInEncodedQuotes_leavesNothingOfIt(String text, String expected) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text.strip())).isEqualTo(expected.strip());
    }

    // A quote, or a ',' '}' ']' that does not close the value, is part of an unquoted value: the end of the password
    // was left in clear. RFC 3986 allows a raw ' and , in a query.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
        "GET /login?password=it's-secret&x=1            | GET /login?password=***&x=1",
        "password=ab,cd&x=1                             | password=***&x=1",
        "password=ab}cd&x=1                             | password=***&x=1",
        "password=ab\"cd&x=1                            | password=***&x=1",
        "{password=ab,cd, user=x}                       | {password=***, user=x}",
        "GET /login?password=%22it's,secret%22&x=1      | GET /login?password=***&x=1",
    })
    void apply_unquotedValueWithQuotesOrCommas_leavesNothingOfIt(String text, String expected) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text.strip())).isEqualTo(expected.strip());
    }

    // A value that starts with ',' '}' or ']', holds a run of them that does not close it, or goes on after its closing
    // quote or bracket, is masked whole: it went out whole, or its end did.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
        "password=,secret&x=1                           | password=***&x=1",
        "password=}secret&x=1                           | password=***&x=1",
        "{password=,abc, user=x}                        | {password=***, user=x}",
        "password=ab,,cd&x=1                            | password=***&x=1",
        "password=ab}}cd&x=1                            | password=***&x=1",
        "password=ab],cd&x=1                            | password=***&x=1",
        "password=\"abc\"def&x=1                        | password=***&x=1",
        "GET /login?password='a'bc&x=1                  | GET /login?password=***&x=1",
        "password={a}bc&x=1                             | password=***&x=1",
        "{password=ab,, user=x}                         | {password=***, user=x}",
        "{a={password=x}}, b=1                          | {a={password=***, b=1",
        "{\"password\":\"abc\",\"x\":1}                   | {\"password\":\"***\",\"x\":1}",
        "password=abc&                                  | password=***",
        "password=a&b&x=1                               | password=***&x=1",
    })
    void apply_valueWithClosingRunsOrTextAfterItsQuote_leavesNothingOfIt(String text, String expected) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text.strip())).isEqualTo(expected.strip());
    }

    // A pass phrase with spaces after ',' '}' ']' or after a closing quote or bracket, and a quote after a JSON key
    // followed by ';': nothing of it is left. A space ends a value only before a key or the end of the line.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
        "password=Hola, mundo2026 user=bob                          | password=*** user=bob",
        "{user=bob, password=Hola, mundo2026}                       | {user=bob, password=***",
        "password=correct horse, battery staple                     | password=***",
        "login failed password: G*?}@, LM4UO user=bob               | login failed password: *** user=bob",
        "password=ab} cd; user=x                                    | password=*** user=x",
        "password: \"Mi clave\" secreta user=bob                    | password: *** user=bob",
        "password=[mi] clave secreta                                | password=***",
        "{\"password\":[];YdXYZ,\"x\":1}                            | {\"password\":***",
        "{\"password\": \"Mi clave\" , \"x\":1}                     | {\"password\": \"***\" , \"x\":1}",
    })
    void apply_passPhraseWithSpaces_leavesNothingOfIt(String text, String expected) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text.strip())).isEqualTo(expected.strip());
    }

    // A JSON field named cookie ends at its closing quote: the rest of the object stays.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
        "{\"cookie\":\"a=b\",\"user\":\"bob\"}                      | {\"cookie\":\"***\",\"user\":\"bob\"}",
        "{\"X-Cookie\":\"a=1; SESSION=x1\",\"user\":\"bob\"}        | {\"X-Cookie\":\"***\",\"user\":\"bob\"}",
        "q=%7B%22cookie%22%3A%22a%3D1%3B%20SESSION%3Ds%22%2C%22user%22%3A%22bob%22%7D x=1"
            + " | q=%7B%22cookie%22%3A%22***%22%2C%22user%22%3A%22bob%22%7D x=1",
        "q=%7B%22X-Cookie%22%3A%22a%3D1%3B%20SESSION%3Ds%22%2C%22user%22%3A%22bob%22%7D"
            + " | q=%7B%22X-Cookie%22%3A%22***%22%2C%22user%22%3A%22bob%22%7D",
    })
    void apply_cookieJsonField_masksOnlyItsValue(String text, String expected) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text.strip())).isEqualTo(expected.strip());
    }

    // Any unquoted key that ends in cookie is masked to the end of the line, also with a prefix: the name of a
    // session cookie, such as Spring's SESSION, does not end in a secret word, so the next pair would stay in clear.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Cookie: lang=es; SESSION=YmFzZTY0c2Vzc2lvbg                      | Cookie: ***",
        "Set-Cookie: SESSION=YmFzZTY0c2Vzc2lvbg; Path=/; HttpOnly          | Set-Cookie: ***",
        "headers: Set-Cookie: SESSION=abc; Path=/                         | headers: Set-Cookie: ***",
        "X-Cookie: lang=es; SESSION=abc123                                | X-Cookie: ***",
        "headers.Cookie: a=1; SESSION=x1                                  | headers.Cookie: ***",
        "request_cookie=a=1; SESSION=x1                                   | request_cookie=***",
        "http.request.header.cookie=a=1; SESSION=abc123; x=y              | http.request.header.cookie=***",
        "tracking_cookie=abc user=x                                       | tracking_cookie=***",
    })
    void apply_cookieHeader_masksEveryCookie(String text, String expected) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text.strip())).isEqualTo(expected.strip());
    }

    static Stream<Arguments> cookieValuesOverLines() {
        return Stream.of(
                Arguments.of("X-Cookie=\"a=1;\nSESSION=s\"", "X-Cookie=***"),
                Arguments.of("X-Cookie=\"a=1;\nSESSION=s\" user=bob\nnext", "X-Cookie=***\nnext"),
                Arguments.of("Cookie: \"a=1;\r\nSESSION=s\"\r\nnext", "Cookie: ***\r\nnext"),
                Arguments.of("X-Cookie='a=1;\nSESSION=s'\nnext", "X-Cookie=***\nnext"),
                Arguments.of("X-Cookie=\\\"a=1;\nSESSION=s\\\"\nnext", "X-Cookie=***\nnext"),
                Arguments.of("X-Cookie=\"a=1;\nSESSION=s", "X-Cookie=***"),
                Arguments.of("X-Cookie=[a=1;\nSESSION=s] x\nnext", "X-Cookie=***\nnext"),
                Arguments.of("Set-Cookie={\"a\":\"1;\nSESSION=s\"}\nnext", "Set-Cookie=***\nnext"),
                Arguments.of("X-Cookie={a=1;\nSESSION=s", "X-Cookie=***"),
                Arguments.of("X-Cookie={\n SESSION: s\n}", "X-Cookie=***"),
                Arguments.of("X-Cookie=[\n \"a=1\",\n \"SESSION=s\"\n]", "X-Cookie=***"),
                Arguments.of("request_cookie='a=1;\n SESSION=s'", "request_cookie=***"),
                Arguments.of("Cookie=[\n \"a=1\",\n \"SESSION=s\"\n]\nnext", "Cookie=***\nnext"),
                Arguments.of("Set-Cookie=[\n \"SESSION=s; Path=/\"\n]\nnext", "Set-Cookie=***\nnext"),
                Arguments.of("{Cookie=[a=1, SESSION=s], user=bob}", "{Cookie=***"));
    }

    // A cookie value that opens a quote or a structure closing on a later line is masked up to its close and then to
    // the end of that line: no line of it is left in clear.
    @ParameterizedTest
    @MethodSource("cookieValuesOverLines")
    void apply_cookieValueOverLines_masksItWhole(String text, String expected) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text)).isEqualTo(expected);
    }

    // The rule of the end of a value, checked with random passwords of printable ASCII and spaces in four contexts: a
    // query URL-encoded, as a client sends it; a query in clear, as a server may log it; a Map.toString; and a
    // message. Nothing of the password is left but the mask, at most its quotes, a final ',' (", " cannot be told from
    // a separator) and white space; the mask may take the rest of the line, never less than the password. A password
    // in clear that holds "&key=" or " key=" is left out: it cannot be told from the next parameter (the debt the
    // rule accepts).
    @ParameterizedTest
    @ValueSource(strings = {"query", "rawQuery", "map", "message"})
    void apply_randomPasswords_leaveNothingOfThem(String context) {
        // Arrange
        Random random = new Random(379);
        for (int run = 0; run < 20_000; run++) {
            char[] characters = new char[8 + random.nextInt(25)];
            for (int i = 0; i < characters.length; i++) {
                characters[i] = (char) (0x20 + random.nextInt(0x7f - 0x20));
            }
            String password = new String(characters);
            if (!context.equals("query") && RAW_NEXT_KEY.matcher(password).find()) {
                continue;
            }
            String prefix;
            String value;
            String suffix;
            switch (context) {
                case "query" -> {
                    prefix = "GET /login?user=bob&password=";
                    value = URLEncoder.encode(password, StandardCharsets.UTF_8);
                    suffix = "&x=1";
                }
                case "rawQuery" -> {
                    prefix = "GET /login?user=bob&password=";
                    value = password;
                    suffix = "&x=1";
                }
                case "map" -> {
                    prefix = "{password=";
                    value = password;
                    suffix = ", user=bob}";
                }
                default -> {
                    prefix = "login failed password=";
                    value = password;
                    suffix = " user=bob";
                }
            }

            // Act
            String masked = PersonalDataMask.apply(prefix + value + suffix);

            // Assert
            assertThat(masked).as(password).startsWith(prefix);
            String left = masked.substring(prefix.length());
            if (left.endsWith(suffix)) {
                left = left.substring(0, left.length() - suffix.length());
            }
            // The quotes of a quoted value, also escaped (\"), a final ',' and white space: nothing else.
            assertThat(left.replace(PersonalDataMask.MASK, "").replaceAll("\\s", "")).as(password)
                    .matches("(?:\\\\?[\"']){0,2},?");
        }
    }

    // URL-encoded JSON whose key is quoted, without the key of the URN in front of it.
    @Test
    void apply_encodedJsonOfAnOffer_masksEachValueAndKeepsTheRest() {
        // Arrange
        String offer = "credential_offer=%7B%22grants%22%3A%7B%22pre-authorized_code%22%3A%22SplxlOBeZQQYbYS6WxSbIA"
                + "%22%2C%22tx_code%22%3A%22493536%22%7D%2C%22credential_issuer%22%3A%22https%3A%2F%2Fissuer.example"
                + "%22%7D";

        // Act
        String masked = PersonalDataMask.apply(offer);

        // Assert
        assertThat(masked).isEqualTo("credential_offer=%7B%22grants%22%3A%7B%22pre-authorized_code%22%3A%22***"
                + "%22%2C%22tx_code%22%3A%22***%22%7D%2C%22credential_issuer%22%3A%22https%3A%2F%2Fissuer.example"
                + "%22%7D");
    }

    @Test
    void apply_hostileTexts_costMillisecondsNotHundreds() {
        // Arrange: the hostile inputs, warmed up; the best of three runs, so a pause of the
        // machine does not count. Design 1.2 section 7: the 1 ms of a normal line includes the mask; a hostile text
        // of 64 KiB is bounded by its length.
        List<String> texts = hostileTexts().map(arguments -> (String) arguments.get()[1]).toList();
        texts.forEach(PersonalDataMask::apply);

        for (String text : texts) {
            long best = Long.MAX_VALUE;
            for (int run = 0; run < 3; run++) {
                // Act
                long start = System.nanoTime();
                PersonalDataMask.apply(text);
                best = Math.min(best, System.nanoTime() - start);
            }

            // Assert
            assertThat(best / 1_000_000).as("%s...", text.substring(0, 12)).isLessThan(100);
        }
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("hostileTexts")
    void apply_hostileText_endsQuicklyOnASmallStack(String name, String text) throws Exception {
        // Arrange: the extra patterns run too, and the stack is the 1 MB of a request thread.
        new MaskProperties(List.of("EXP-[0-9]{6}")).apply();
        AtomicReference<Object> result = new AtomicReference<>();
        Thread thread = new Thread(null, () -> {
            try {
                result.set(PersonalDataMask.apply(text));
            } catch (Throwable failure) {
                result.set(failure);
            }
        }, "mask", 1024 * 1024);

        // Act
        long start = System.nanoTime();
        thread.start();
        thread.join(2_000);
        long millis = (System.nanoTime() - start) / 1_000_000;

        // Assert
        assertThat(thread.isAlive()).as("still masking after %d ms", millis).isFalse();
        assertThat(result.get()).isInstanceOf(String.class);
        assertThat(millis).isLessThan(1_000);
    }

    // An SD-JWT: the JWS, two disclosures with personal data, and with or without a key binding JWT.
    static final String DISCLOSURE_1 = "WyJfMjZiYzRMVC1hYzZxMktJNmNCVzVlcyIsImZhbWlseV9uYW1lIiwiTcO2Yml1cyJd";
    static final String DISCLOSURE_2 = "WyJlbHVWNU9nM2dTTklJOEVZbnN4QV9BIiwiZ2l2ZW5fbmFtZSIsIkVyaWthIl0";
    static final String KB_JWT = "eyJhbGciOiJFUzI1NiIsInR5cCI6ImtiK2p3dCJ9.eyJub25jZSI6IjEyMzQifQ.a2Itc2ln";
    static final String SD_JWT = JWT + "~" + DISCLOSURE_1 + "~" + DISCLOSURE_2 + "~";

    @ParameterizedTest
    @ValueSource(strings = {"credential " + SD_JWT + " issued", "vp " + SD_JWT + KB_JWT + " sent",
        "\"" + SD_JWT + "\"", "credential=" + SD_JWT + "&state=1"})
    void apply_sdJwt_masksTheJwsTheDisclosuresAndTheKeyBinding(String text) {
        // Act
        String masked = PersonalDataMask.apply(text);

        // Assert
        assertThat(masked).contains(PersonalDataMask.MASK).doesNotContain("eyJ").doesNotContain("~")
                .doesNotContain(DISCLOSURE_1).doesNotContain(DISCLOSURE_2).doesNotContain("Wy")
                .doesNotContain("a2Itc2ln");
    }

    // The anchor of the JWT pattern still finds a JWT after a space, an '=' or a quote.
    @ParameterizedTest
    @ValueSource(strings = {"t " + JWT, "id_token=" + JWT + "&state=1", "\"" + JWT + "\"", "(" + JWT + ")"})
    void apply_jwtAfterADelimiter_isMasked(String text) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text)).doesNotContain("eyJ").contains(PersonalDataMask.MASK);
    }

    // Values by key that ended early or were left half masked.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "password=\"abc                                 | password=\"***",
        "{\"password\":[\"s3cr3t\",\"two\"]} after         | {\"password\":***} after",
        "password={\"v\":\"s3cr3t\"} after=1               | password=*** after=1",
        "password=[a, b] next                          | password=***",
        "password=[a, b] next=1                        | password=*** next=1",
        "{\"secret\":{\"a\":{\"b\":1},\"c\":\"s3\"},\"u\":1}   | {\"secret\":***,\"u\":1}",
        "{\\\"password\\\":\\\"ab\\\\c\\\"} tail         | {\\\"password\\\":\\\"***\\\"} tail",
    })
    void apply_keyedValueThatEndsLateOrNever_isMaskedWhole(String text, String expected) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(text.strip())).isEqualTo(expected.strip());
    }

    @Test
    void apply_quotedValueWithManyEscapes_isMaskedWhole() {
        // Arrange: a serialized token with more escapes than the old bound of 32, and then a field.
        String text = "{\"password\":\"" + "\\/".repeat(40) + "s3cr3t\"} user=1";

        // Act & Assert
        assertThat(PersonalDataMask.apply(text)).isEqualTo("{\"password\":\"***\"} user=1");
    }

    @Test
    void apply_quotedValueOfEscapesOverTheStack_isMaskedWithoutLosingTheRest() throws Exception {
        // Arrange: 32 000 escapes on the stack of a request thread; the text after the value is kept.
        String text = "password=\"" + "\\a".repeat(32_000) + "\" user=1";
        AtomicReference<Object> result = new AtomicReference<>();
        Thread thread = new Thread(null, () -> result.set(PersonalDataMask.apply(text)), "mask", 1024 * 1024);

        // Act
        thread.start();
        thread.join(2_000);

        // Assert
        assertThat(result.get()).isEqualTo("password=\"***\" user=1");
    }

    // The cut never leaves the start of a value it splits.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "juan.perez@example.es tail                 | juan",
        "12345678Z tail                             | 1234",
        JWT + " tail                                | eyJ",
        "{\"password\":\"SuperSecretValue123\"}     | Super",
        "Authorization: Bearer abcdefghijklmnop     | abcd",
    })
    void apply_cutInsideAValue_leavesNoPrefixOfIt(String tail, String prefix) {
        // Arrange: the cut falls inside the value, a few characters after its start.
        String text = "x".repeat(PersonalDataMask.MAX_LENGTH - 6 - tail.strip().indexOf(prefix.strip())) + " "
                + tail.strip();

        // Act
        String masked = PersonalDataMask.apply(text);

        // Assert
        assertThat(masked).endsWith(PersonalDataMask.CUT).doesNotContain(prefix.strip());
    }

    @Test
    void apply_textLongerThanTheLimit_isCutAndSaysSo() {
        // Arrange
        String text = "a".repeat(PersonalDataMask.MAX_LENGTH) + " otp=123456";

        // Act
        String masked = PersonalDataMask.apply(text);

        // Assert
        assertThat(masked).hasSize(PersonalDataMask.MAX_LENGTH + PersonalDataMask.CUT.length())
                .endsWith(PersonalDataMask.CUT).doesNotContain("123456");
    }

    @Test
    void apply_extraPatternThatOverflowsTheStack_masksTheWholeText() throws Exception {
        // Arrange: a repeated group recurses once per character in java.util.regex.
        new MaskProperties(List.of("(?:a|b)*c")).apply();
        String text = "x@y.es " + "a".repeat(60_000);
        AtomicReference<Object> result = new AtomicReference<>();
        Thread thread = new Thread(null, () -> {
            try {
                result.set(PersonalDataMask.apply(text));
            } catch (Throwable failure) {
                result.set(failure);
            }
        }, "mask", 256 * 1024);

        // Act
        thread.start();
        thread.join(5_000);

        // Assert
        assertThat(result.get()).isEqualTo(PersonalDataMask.MASK);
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
    @CsvSource({"otp, 123456", "password, hunter2", "access_token, opaque", "PIN, 1234", "clientSecret, abc",
        "pre-authorized_code, SplxlOBeZQQYbYS6", "code_verifier, dBjftJeZ4CVP", "c_nonce, tZignsnFbp",
        "Cookie, SESSION=abc", "JSESSIONID, 9a8b7c"})
    void apply_secretKey_masksTheWholeValue(String key, String value) {
        // Act & Assert
        assertThat(PersonalDataMask.apply(key, value)).isEqualTo(PersonalDataMask.MASK);
    }

    @Test
    void isSecretKey_keyOfOneMebibyte_endsQuickly() {
        // Arrange: a key is not cut at MAX_LENGTH.
        String key = "a".repeat(1024 * 1024) + "_token";
        PersonalDataMask.isSecretKey(key);

        // Act
        long start = System.nanoTime();
        boolean secret = PersonalDataMask.isSecretKey(key);
        long millis = (System.nanoTime() - start) / 1_000_000;

        // Assert
        assertThat(secret).isTrue();
        assertThat(millis).isLessThan(100);
    }

    @Test
    void isSecretKey_keyLongerThan48CharactersEndingInASecretWord_isSecret() {
        // Act & Assert: the JSON and the MDC follow the text.
        assertThat(PersonalDataMask.isSecretKey("x".repeat(50) + "_token")).isTrue();
        assertThat(PersonalDataMask.apply("x".repeat(50) + "_token", "abc")).isEqualTo(PersonalDataMask.MASK);
    }

    @Test
    void apply_otherKey_masksTheValueAsText() {
        // Act & Assert
        assertThat(PersonalDataMask.apply("user", "x@y.es")).isEqualTo(PersonalDataMask.MASK);
        assertThat(PersonalDataMask.apply("path", "/credentials")).isEqualTo("/credentials");
    }

    // An error code, a country code or the lifetime of a c_nonce are not secrets.
    @ParameterizedTest
    @ValueSource(strings = {"code", "errorCode", "country_code", "status-code", "c_nonce_expires_in"})
    void apply_keyThatOnlyLooksLikeASecret_keepsTheValue(String key) {
        // Act & Assert
        assertThat(PersonalDataMask.isSecretKey(key)).isFalse();
        assertThat(PersonalDataMask.apply(key, "ES-42")).isEqualTo("ES-42");
        assertThat(PersonalDataMask.apply(key + "=ES-42")).isEqualTo(key + "=ES-42");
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
