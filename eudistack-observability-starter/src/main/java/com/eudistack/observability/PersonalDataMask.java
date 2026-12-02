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
 *
 * <p>The cost is bounded (design §7, SEC-27): every quantifier that can repeat over attacker text has an upper bound
 * or runs over a single character class, which {@code java.util.regex} matches without recursion; a text longer than
 * {@value #MAX_LENGTH} characters is cut, and the cut is said in the text. If a pattern still overflows the stack,
 * the whole text becomes {@value #MASK}: the original never goes out.
 */
public final class PersonalDataMask {

    /** What replaces a masked value. */
    public static final String MASK = "***";

    /** Characters masked; the rest of a longer text is cut and replaced by {@link #CUT}. */
    public static final int MAX_LENGTH = 65_536;

    /** What ends a text cut at {@link #MAX_LENGTH}. */
    public static final String CUT = "...[cut]";

    /** The names of a key whose value is a secret: alone, or at the end of a longer key of at most 48 characters. */
    private static final String SECRET_KEY =
            "[\\w.-]{0,48}?(?:password|passwd|pwd|secret|token|api[_-]?key|otp(?:[_-]?code)?|pin(?:[_-]?code)?|tx_code)";

    private static final Pattern SECRET_KEY_NAME = Pattern.compile("(?i)" + SECRET_KEY);

    private static final Pattern AUTHORIZATION_SCHEME =
            Pattern.compile("(?i)\\b(Bearer|Basic|DPoP)(\\s++)[A-Za-z0-9._~+/=-]++");

    /*
     * Not \b: '-' is not a word character, so "eyJ-eyJ-..." would start a match at every eyJ and read the rest of the
     * run each time (review EUD-379 B7). The look-behind starts it once per base64url run.
     */
    private static final Pattern JWT =
            Pattern.compile("(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]*+(?:\\.[A-Za-z0-9_-]*+){1,4}");

    /*
     * Key, then an optional closing quote (also escaped, \"), then ':' or '=' (also URL-encoded, %3A or %3D), then the
     * value: quoted with escapes inside, quoted with escaped quotes (JSON inside a message), or unquoted up to the end
     * of the line or a delimiter of a structure (& , } ]). An unquoted value takes spaces and ';' with it, up to the
     * next "key=" or "key:" (NEXT_KEY): it is safer to mask the rest of the line than to leave the tail of a password.
     */
    private static final Pattern SECRET_BY_KEY = Pattern.compile("(?i)(\\b" + SECRET_KEY
            + "\\b(?:\\\\?[\"'])?\\s{0,8}(?:[:=]|%3[ad])\\s{0,8})"
            + "(\\\\\"[^\"\\\\]*+\\\\\"|\"[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+){0,32}\"|'[^'\\\\]*+(?:\\\\.[^'\\\\]*+){0,32}'"
            + "|[^\\s\"'&,}\\]][^\\r\\n\"'&,}\\]]*+)");

    private static final Pattern NEXT_KEY = Pattern.compile("(?<=\\s)[\\w.-]{1,64}\\s{0,8}[:=]");

    /* Local part of at most 64 characters, at most 10 labels of at most 63 characters: RFC 5321 limits. */
    private static final Pattern EMAIL = Pattern.compile(
            "(?i)[a-z0-9._%+-]{1,64}(?:@|%40)[a-z0-9-]{1,63}(?:\\.[a-z0-9-]{1,63}){0,9}\\.[a-z]{2,63}");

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
        String bounded = text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH) + CUT : text;
        try {
            return mask(bounded);
        } catch (StackOverflowError e) {
            // A pattern recursed too deep (an extra pattern of the service): nothing of the original goes out.
            return MASK;
        }
    }

    private static String mask(String text) {
        String masked = replace(AUTHORIZATION_SCHEME, text, match -> match.group(1) + match.group(2) + MASK);
        masked = replace(JWT, masked, match -> MASK);
        masked = maskSecretsByKey(masked);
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

    private static String maskSecretsByKey(String text) {
        Matcher match = SECRET_BY_KEY.matcher(text);
        StringBuilder result = null;
        int copied = 0;
        int from = 0;
        while (from < text.length() && match.find(from)) {
            if (result == null) {
                result = new StringBuilder(text.length());
            }
            String value = match.group(2);
            int valueEnd = match.end(2);
            String masked;
            if (value.startsWith("\\\"")) {
                masked = "\\\"" + MASK + "\\\"";
            } else if (value.charAt(0) == '"' || value.charAt(0) == '\'') {
                masked = value.charAt(0) + MASK + value.charAt(0);
            } else {
                masked = MASK;
                Matcher nextKey = NEXT_KEY.matcher(text).region(match.start(2), match.end(2));
                if (nextKey.find()) {
                    valueEnd = nextKey.start();
                    while (valueEnd > match.start(2) && Character.isWhitespace(text.charAt(valueEnd - 1))) {
                        valueEnd--;
                    }
                }
            }
            result.append(text, copied, match.start()).append(match.group(1)).append(masked);
            copied = valueEnd;
            from = valueEnd;
        }
        if (result == null) {
            return text;
        }
        return result.append(text, copied, text.length()).toString();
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
