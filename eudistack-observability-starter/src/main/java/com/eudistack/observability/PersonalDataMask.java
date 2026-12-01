package com.eudistack.observability;

import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one mask of personal data and secrets of the platform (design AD-5, ac.md AC-06). It runs on the text line, on
 * every string value of the JSON line and on the OTLP log record. The base patterns always apply and cannot be turned
 * off; the patterns of {@code eudistack.observability.mask.extra-patterns} apply after them.
 *
 * <p>Base patterns: JWT; the credential after {@code Bearer}, {@code Basic} or {@code DPoP} (the scheme word is
 * kept); e-mail addresses, also with {@code %40}; the value of a password, secret, token, API key, OTP, PIN or
 * {@code tx_code} given by its key ({@code key=value}, {@code key: value}, {@code "key":"value"}; the key is kept);
 * NIE; DNI; and a 9-digit number (the number of a colegiado). A masked value becomes {@value #MASK}, with no prefix
 * of the original left.
 */
public final class PersonalDataMask {

    /** What replaces a masked value. */
    public static final String MASK = "***";

    /** The names of a key whose value is a secret: alone, or at the end of a longer key. */
    private static final String SECRET_KEY =
            "[\\w.-]*?(?:password|passwd|pwd|secret|token|api[_-]?key|otp(?:[_-]?code)?|pin(?:[_-]?code)?|tx_code)";

    private static final Pattern SECRET_KEY_NAME = Pattern.compile("(?i)" + SECRET_KEY);

    private static final Pattern AUTHORIZATION_SCHEME =
            Pattern.compile("(?i)\\b(Bearer|Basic|DPoP)(\\s+)[A-Za-z0-9._~+/=-]+");

    private static final Pattern JWT = Pattern.compile("\\beyJ[A-Za-z0-9_-]*(?:\\.[A-Za-z0-9_-]*){1,4}");

    private static final Pattern SECRET_BY_KEY = Pattern.compile(
            "(?i)(\\b" + SECRET_KEY + "\\b[\"']?\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|[^\\s\"',;&}\\]]+)");

    private static final Pattern EMAIL =
            Pattern.compile("(?i)[a-z0-9._%+-]+(?:@|%40)[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z]{2,}");

    private static final Pattern NIE = Pattern.compile("(?i)\\b[XYZ]-?\\d{7}-?[A-HJ-NP-TV-Z]\\b");

    private static final Pattern DNI = Pattern.compile("(?i)\\b\\d{8}-?[A-HJ-NP-TV-Z]\\b");

    private static final Pattern COLEGIADO = Pattern.compile("\\b\\d{9}\\b");

    private static volatile List<Pattern> extraPatterns = List.of();

    private PersonalDataMask() {
    }

    /** Masks the base patterns and then the extra ones; {@code null} stays {@code null}. */
    public static String apply(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = replace(AUTHORIZATION_SCHEME, text, match -> match.group(1) + match.group(2) + MASK);
        masked = replace(JWT, masked, match -> MASK);
        masked = replace(SECRET_BY_KEY, masked, PersonalDataMask::maskKeyedValue);
        masked = replace(EMAIL, masked, match -> MASK);
        masked = replace(NIE, masked, match -> MASK);
        masked = replace(DNI, masked, match -> MASK);
        masked = replace(COLEGIADO, masked, match -> MASK);
        for (Pattern extra : extraPatterns) {
            masked = replace(extra, masked, match -> MASK);
        }
        return masked;
    }

    /**
     * Masks a value that comes with its own key, such as an MDC entry or a JSON field: the whole value when the key
     * names a secret, otherwise the value as text.
     */
    public static String apply(String key, String value) {
        if (value == null) {
            return null;
        }
        if (key != null && SECRET_KEY_NAME.matcher(key).matches()) {
            return MASK;
        }
        return apply(value);
    }

    /** Sets the extra patterns; already compiled and validated by {@link MaskProperties}. */
    static void extraPatterns(List<Pattern> patterns) {
        extraPatterns = List.copyOf(patterns);
    }

    private static String maskKeyedValue(Matcher match) {
        String value = match.group(2);
        char first = value.charAt(0);
        String masked = first == '"' || first == '\'' ? first + MASK + first : MASK;
        return match.group(1) + masked;
    }

    private static String replace(Pattern pattern, String text, Function<Matcher, String> replacement) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        StringBuilder result = new StringBuilder(text.length());
        do {
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement.apply(matcher)));
        } while (matcher.find());
        matcher.appendTail(result);
        return result.toString();
    }
}
