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
 * <p>Base patterns: JWT, and SD-JWT with its disclosures; the credential after {@code Bearer}, {@code Basic} or
 * {@code DPoP} (the scheme word is kept); e-mail addresses, also with {@code %40}; the value of a password, secret,
 * token, API key, OTP, PIN, {@code tx_code}, pre-authorized code, authorization code, {@code code_verifier},
 * {@code c_nonce}, cookie or session id given by its key ({@code key=value}, {@code key: value},
 * {@code "key":"value"}; the key is kept); NIE; DNI; and a 9-digit number (the number of a colegiado). A masked
 * value becomes {@value #MASK}, with no prefix of the original left.
 *
 * <p>The cost is bounded (design §7, SEC-27): every quantifier that can repeat over attacker text has an upper bound
 * or is possessive, which {@code java.util.regex} matches without recursion and without going back; a pattern that
 * can start inside a run of characters starts only at the beginning of the run, so the run is read once. A text
 * longer than {@value #MAX_LENGTH} characters is cut before it is masked, and the cut is said in the text. The cut
 * never splits a word: it goes back to the start of the word it falls in, so no prefix of a JWT, an e-mail or a DNI
 * is left. If a pattern still overflows the stack, the whole text becomes {@value #MASK}: the original never goes
 * out.
 */
public final class PersonalDataMask {

    /** What replaces a masked value. */
    public static final String MASK = "***";

    /** Characters masked; the rest of a longer text is cut and replaced by {@link #CUT}. */
    public static final int MAX_LENGTH = 65_536;

    /** What ends a text cut at {@link #MAX_LENGTH}. */
    public static final String CUT = "...[cut]";

    /*
     * The names of a key whose value is a secret: alone, or at the end of a longer key.
     * Besides the generic ones, those of OID4VCI and OAuth that carry a secret or a value bound to one: the
     * pre-authorized code, the authorization code, the PKCE verifier and the c_nonce; and the session: cookie and
     * session id. A key named just "code" is not one: it is also the code of an error or of a country.
     */
    private static final String SECRET_WORD = "(?:password|passwd|pwd|secret|token|api[_-]?key"
            + "|otp(?:[_-]?code)?|pin(?:[_-]?code)?|tx_code"
            + "|pre[_-]?authori[sz]ed[_-]?code|(?:authori[sz]ation|auth)[_-]?code|code[_-]?verifier|c[_-]?nonce"
            + "|cookie|session[_-]?id)";

    /* A key that ends in a secret word, whatever its length: the same rule as a key in the text. */
    private static final Pattern SECRET_KEY_NAME = Pattern.compile("(?i)" + SECRET_WORD + "$");

    private static final Pattern AUTHORIZATION_SCHEME =
            Pattern.compile("(?i)\\b(Bearer|Basic|DPoP)(\\s++)[A-Za-z0-9._~+/=-]++");

    /*
     * Not \b: '-' is not a word character, so "eyJ-eyJ-..." would start a match at every eyJ and read the rest of the
     * run each time. The look-behind starts it once per base64url run.
     * An SD-JWT goes on after the JWS with '~' and its disclosures, base64url of the personal data, and may end with
     * a key binding JWT: everything after the JWS up to the last '~' segment is part of the match.
     */
    private static final Pattern JWT = Pattern.compile(
            "(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]*+(?:\\.[A-Za-z0-9_-]*+){1,4}(?:~[A-Za-z0-9._-]*+)*+");

    /*
     * Key, then an optional closing quote (also escaped, \", or URL-encoded, %22 or %27), then ':' or '=' (also
     * URL-encoded, %3A or %3D), then the value (group 2):
     * - quoted with escaped quotes (JSON inside a message), quoted with any number of escapes inside, or single-quoted;
     *   a quote that is not closed runs to the end of the text, which is what a cut or a broken line leaves;
     * - quoted with a URL-encoded quote, only when the key was closed with one too: URL-encoded JSON, as the
     *   pre-authorized code inside a credential_offer. The end is found in Java
     *   (encodedQuotedEnd): the same quote, not after an encoded backslash, and followed by a delimiter; otherwise the
     *   value runs to the end of the line. "key=%22..." without an encoded quote on the key is an unquoted value;
     * - the opening '[' or '{' of a structure, masked up to its closing bracket (structureEnd);
     * - the first character of an unquoted value, whatever it is but a space or a quote.
     * A quoted value or a structure ends at its closing quote or bracket only when what follows ends a value
     * (endsAValue); otherwise the quote or bracket was part of an unquoted password, and the value is masked as one.
     * The end of an unquoted value (unquotedEnd), the rule the tests check with random passwords:
     *   | what comes in the value                          | ends it?                                          |
     *   | end of the text, '\r' or '\n'                     | yes                                               |
     *   | '&' followed by "key=" or "key:"                 | yes: the next parameter of a query                |
     *   | a white space followed by "key=" or "key:"       | yes: the next field of a message                  |
     *   | a run of ',' '}' ']' followed by the end of the  | yes: before its last ',' if the run ends in one   |
     *   | text or line, '&' + key, or white space + key,   | (", " of a Map), after the whole run otherwise: a |
     *   | end of the text or of the line                   | '}' or ']' may be the end of the password         |
     *   | any other character: a quote, ';', a space or a  | no: it is masked with the value                   |
     *   | ',' '}' ']' '&' followed by anything else        |                                                   |
     * A closing quote or bracket after an unquoted key ends the value under the same rule, without the run; after a
     * quoted key (JSON) any white space or ',' '}' ']' before the next key ends it too. When it does not, the quoted
     * part or the structure is part of the password and the value goes on after it as an unquoted one.
     * So a password, also a pass phrase with spaces, never leaves more than a final ',' in clear, and the mask takes
     * more than the value when the line goes on without one of those ends (",\"x\":1" after an unquoted value, or a
     * message without a key after it): it is safer to mask the rest of the line than to leave the tail of a password.
     * Left out, as debt: a raw password that holds "&key=" or " key=", which cannot be told from the next parameter.
     * Also left out, as debt: JSON escaped twice, whose quotes inside a value cannot be told from its end.
     * The value of any key that ends in "cookie" (Cookie, Set-Cookie, X-Cookie, http.request.header.cookie) runs to
     * the end of the line, unless the key is quoted, also with a URL-encoded quote (a JSON field, whose value ends at
     * its closing quote): a cookie header holds pairs "name=value" whose names, such as Spring's SESSION, do not end
     * in a secret word. A value that opens a quote or a structure closing on a later line is masked up to its close
     * and then to the end of that line.
     * The ends of the last two are found by walking the text once, not by the pattern, so a line of many keys costs
     * its length and not its length times the number of keys.
     * The match starts at the secret word, not at the start of the key: what comes before it is copied as it is, and
     * trying every prefix of up to 48 characters at every word boundary cost hundreds of milliseconds on a long run
     * of word characters. A secret word at the end of a key of any length is masked.
     */
    private static final Pattern SECRET_BY_KEY = Pattern.compile("(?i)(" + SECRET_WORD
            + "\\b(?:(?<keyClose>\\\\?[\"'])|(?<keyQuote>%2[27]))?\\s{0,8}(?:[:=]|%3[ad])\\s{0,8})"
            + "(?<value>\\\\\"(?:[^\"\\\\]++|\\\\(?!\")[\\s\\S]?)*+(?:\\\\\"|\\z)"
            + "|\"[^\"\\\\]*+(?:\\\\[\\s\\S]?[^\"\\\\]*+)*+(?:\"|\\z)"
            + "|'[^'\\\\]*+(?:\\\\[\\s\\S]?[^'\\\\]*+)*+(?:'|\\z)"
            + "|%2[27]"
            + "|[\\[{]"
            + "|[^\\s\"'])");

    /* A key that ends an unquoted value; tried only right after a white space or a '&'. */
    private static final Pattern NEXT_KEY = Pattern.compile("[\\w.-]{1,64}\\s{0,8}[:=]");

    /* The longest text NEXT_KEY can match. */
    private static final int NEXT_KEY_SPAN = 64 + 8 + 1;

    /* The characters of a word the cut does not split: those of a JWT, a credential, an e-mail and a DNI or NIE. */
    private static final String WORD_SYMBOLS = "._%+@~/=-";

    /* E-mail limits of RFC 5321: at most 10 labels before the top-level domain, at most 63 characters each. */
    private static final int MAX_LABELS = 11;
    private static final int MAX_LABEL_LENGTH = 63;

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
        boolean cut = text.length() > MAX_LENGTH;
        String bounded = cut ? text.substring(0, cutPoint(text)) : text;
        try {
            String masked = mask(bounded);
            return cut ? masked + CUT : masked;
        } catch (StackOverflowError e) {
            // A pattern recursed too deep (an extra pattern of the service): nothing of the original goes out.
            return MASK;
        }
    }

    /*
     * Masking after the cut would leave the prefix of a value that the cut splits. The cut goes
     * back to the start of the word it falls in; a value by key that it splits is masked to the end of the text.
     */
    private static int cutPoint(String text) {
        int cut = MAX_LENGTH;
        while (cut > 0 && isWordCharacter(text.charAt(cut - 1)) && isWordCharacter(text.charAt(cut))) {
            cut--;
        }
        if (cut > 0 && Character.isHighSurrogate(text.charAt(cut - 1))) {
            cut--;
        }
        return cut;
    }

    private static boolean isWordCharacter(char character) {
        return Character.isLetterOrDigit(character) || WORD_SYMBOLS.indexOf(character) >= 0;
    }

    private static String mask(String text) {
        String masked = replace(AUTHORIZATION_SCHEME, text, match -> match.group(1) + match.group(2) + MASK);
        masked = replace(JWT, masked, match -> MASK);
        masked = maskSecretsByKey(masked);
        masked = maskEmails(masked);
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
        if (isSecretKey(key)) {
            return MASK;
        }
        return apply(value);
    }

    /** Whether a key names a secret, whose whole value is masked whatever it holds. */
    public static boolean isSecretKey(String key) {
        // Only the tail can hold the secret word, whose longest form has 19 characters: the cost does not grow with
        // the key.
        return key != null && SECRET_KEY_NAME.matcher(key).region(Math.max(0, key.length() - 32), key.length()).find();
    }

    /** Sets the extra patterns; already compiled and validated by {@link MaskProperties}. */
    static void extraPatterns(List<Pattern> patterns) {
        extraPatterns = List.copyOf(patterns);
    }

    private static String maskSecretsByKey(String text) {
        Matcher match = SECRET_BY_KEY.matcher(text);
        Matcher nextKey = NEXT_KEY.matcher(text);
        StringBuilder result = null;
        int copied = 0;
        int from = 0;
        while (from < text.length() && match.find(from)) {
            if (result == null) {
                result = new StringBuilder(text.length());
            }
            String value = match.group("value");
            int valueStart = match.start("value");
            int valueEnd = match.end("value");
            String masked;
            boolean json = match.group("keyClose") != null;
            if (!json && match.group("keyQuote") == null && isCookie(match.group(1))) {
                masked = MASK;
                // A quote or a structure that closes on a later line is masked whole, and then the rest of that line.
                valueEnd = lineEnd(text, value.length() == 1 && (value.charAt(0) == '[' || value.charAt(0) == '{')
                        ? structureEnd(text, valueStart) : valueEnd);
            } else if (value.startsWith("\\\"")) {
                boolean closed = value.length() > 3 && value.endsWith("\\\"");
                if (!closed || endsAValue(text, valueEnd, nextKey, json, json)) {
                    masked = closed ? "\\\"" + MASK + "\\\"" : "\\\"" + MASK;
                } else {
                    masked = MASK;
                    valueEnd = unquotedEnd(text, valueEnd, nextKey);
                }
            } else if (value.length() == 3 && value.charAt(0) == '%') {
                if (match.group("keyQuote") != null) {
                    valueEnd = encodedQuotedEnd(text, valueStart, value);
                    masked = valueEnd >= valueStart + 6 && text.regionMatches(valueEnd - 3, value, 0, 3)
                            ? value + MASK + value : value + MASK;
                } else {
                    masked = MASK;
                    valueEnd = unquotedEnd(text, valueStart, nextKey);
                }
            } else if (value.charAt(0) == '"' || value.charAt(0) == '\'') {
                char quote = value.charAt(0);
                boolean closed = value.length() > 1 && value.charAt(value.length() - 1) == quote
                        && !escaped(value, value.length() - 1);
                if (!closed || endsAValue(text, valueEnd, nextKey, json, json)) {
                    masked = closed ? quote + MASK + quote : quote + MASK;
                } else {
                    masked = MASK;
                    valueEnd = unquotedEnd(text, valueEnd, nextKey);
                }
            } else if (value.charAt(0) == '[' || value.charAt(0) == '{') {
                masked = MASK;
                valueEnd = structureEnd(text, valueStart);
                if (!endsAValue(text, valueEnd, nextKey, json, json)) {
                    // The rest goes on after the structure, which is not walked again: a text costs its length.
                    valueEnd = unquotedEnd(text, valueEnd, nextKey);
                }
            } else {
                masked = MASK;
                valueEnd = unquotedEnd(text, valueStart, nextKey);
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

    /* Whether the character at index is escaped by an odd number of backslashes before it. */
    private static boolean escaped(String value, int index) {
        int backslashes = 0;
        for (int i = index - 1; i > 0 && value.charAt(i) == '\\'; i--) {
            backslashes++;
        }
        return backslashes % 2 == 1;
    }

    /*
     * The end of a value that opens with '[' or '{': its closing bracket, counted outside double-quoted strings, or
     * the end of the text. Not the end of the line: a pretty-printed structure spans several.
     */
    private static int structureEnd(String text, int start) {
        int depth = 0;
        boolean inString = false;
        for (int i = start; i < text.length(); i++) {
            char character = text.charAt(i);
            if (inString) {
                if (character == '\\') {
                    i++;
                } else if (character == '"') {
                    inString = false;
                }
            } else if (character == '"') {
                inString = true;
            } else if (character == '[' || character == '{') {
                depth++;
            } else if ((character == ']' || character == '}') && --depth == 0) {
                return i + 1;
            }
        }
        return text.length();
    }

    /*
     * The end of a value in URL-encoded quotes, at start: after the same quote, when it is not escaped by an encoded
     * backslash (%5C) and a delimiter follows it (the end, a white space, '&', or an encoded ',' '}' ']'); a quote
     * followed by anything else is part of the value. Without such a quote, the value runs to the end of the line: a
     * raw space or '&' inside it does not end it either.
     */
    private static int encodedQuotedEnd(String text, int start, String quote) {
        int i = start + 3;
        while (i < text.length()) {
            char character = text.charAt(i);
            if (character == '\r' || character == '\n') {
                return i;
            }
            if (text.regionMatches(true, i, "%5C", 0, 3)) {
                i += i + 3 < text.length() && text.charAt(i + 3) == '%' ? 6 : 4;
                continue;
            }
            if (text.regionMatches(true, i, quote, 0, 3)) {
                int after = i + 3;
                if (after >= text.length() || Character.isWhitespace(text.charAt(after)) || text.charAt(after) == '&'
                        || text.regionMatches(true, after, "%2C", 0, 3) || text.regionMatches(true, after, "%7D", 0, 3)
                        || text.regionMatches(true, after, "%5D", 0, 3)) {
                    return after;
                }
                i = after;
                continue;
            }
            i++;
        }
        return text.length();
    }

    /* The end of an unquoted value that starts at start: the rule of the table above SECRET_BY_KEY. */
    private static int unquotedEnd(String text, int start, Matcher nextKey) {
        int end = start;
        while (end < text.length()) {
            char character = text.charAt(end);
            if (character == '\r' || character == '\n') {
                break;
            }
            if ((character == '&' || Character.isWhitespace(character)) && keyAt(text, end + 1, nextKey)) {
                break;
            }
            if (isClosingDelimiter(character)) {
                int runEnd = end;
                while (runEnd < text.length() && isClosingDelimiter(text.charAt(runEnd))) {
                    runEnd++;
                }
                if (endsAValue(text, runEnd, nextKey, false, true)) {
                    end = text.charAt(runEnd - 1) == ',' ? runEnd - 1 : runEnd;
                    break;
                }
                end = runEnd;
                continue;
            }
            end++;
        }
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    /*
     * Whether what comes at index ends a value: the end of the text or of the line; a white space followed, after at
     * most 8 spaces or tabs, by a key, the end of the text or of the line; or '&' followed by a key. With runs, first
     * a run of ',' '}' ']'. In JSON (the key was quoted too) the closing quote is reliable: any white space after it
     * ends the value, and so does a run followed by the next key, "x" or \"x\".
     * A quoted value or a structure after an unquoted key ends only without a run: its quote or bracket may be part of
     * the password, and a '}' or ']' after it the end of that password.
     */
    private static boolean endsAValue(String text, int index, Matcher nextKey, boolean json, boolean runs) {
        int i = index;
        boolean run = false;
        while (runs && i < text.length() && isClosingDelimiter(text.charAt(i))) {
            i++;
            run = true;
        }
        if (i == text.length() || text.charAt(i) == '\r' || text.charAt(i) == '\n') {
            return true;
        }
        char next = text.charAt(i);
        if (Character.isWhitespace(next)) {
            return json || keyOrLineEndAfterSpaces(text, i, nextKey);
        }
        if (next == '&') {
            return keyAt(text, i + 1, nextKey);
        }
        return json && run && (next == '"' || next == '\\' && i + 1 < text.length() && text.charAt(i + 1) == '"');
    }

    /* Whether, after at most 8 spaces or tabs from index, comes a key, the end of the text or of the line. */
    private static boolean keyOrLineEndAfterSpaces(String text, int index, Matcher nextKey) {
        int i = index;
        while (i < text.length() && i - index < 8 && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        return i == text.length() || text.charAt(i) == '\r' || text.charAt(i) == '\n' || keyAt(text, i, nextKey);
    }

    private static boolean keyAt(String text, int index, Matcher nextKey) {
        return index < text.length()
                && nextKey.region(index, Math.min(text.length(), index + NEXT_KEY_SPAN)).lookingAt();
    }

    /*
     * Whether the secret word is "cookie": with the match starting at the word, also a longer key that ends in it,
     * such as Set-Cookie, X-Cookie, headers.Cookie or OpenTelemetry's http.request.header.cookie.
     */
    private static boolean isCookie(String key) {
        return key.regionMatches(true, 0, "cookie", 0, 6);
    }

    private static int lineEnd(String text, int start) {
        int end = start;
        while (end < text.length() && text.charAt(end) != '\r' && text.charAt(end) != '\n') {
            end++;
        }
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    /*
     * E-mail addresses, also with a URL-encoded '@' (%40). Not a pattern: a pattern that starts once per run of
     * local-part characters misses an address right after another one, or one with "%40" inside its local
     * part, and one that starts anywhere reads the run again at every start.
     * One pass finds each '@' or "%40"; the local part is the run of local-part characters before it, back to the
     * end of the previous address (a "%2C" or "%0A" between two addresses goes with the second one); the domain is
     * read forward, at most 11 labels, and ends at its last top-level domain of at least two letters. Each '@' costs
     * at most the length of the domain it reads, so a text costs its length.
     */
    private static String maskEmails(String text) {
        StringBuilder result = null;
        int copied = 0;
        int runStart = 0;
        int i = 0;
        while (i < text.length()) {
            char character = text.charAt(i);
            int at = character == '@' ? 1 : text.startsWith("%40", i) ? 3 : 0;
            if (at > 0) {
                int localStart = Math.max(runStart, copied);
                int domainEnd = localStart < i ? domainEnd(text, i + at) : -1;
                if (domainEnd > 0) {
                    if (result == null) {
                        result = new StringBuilder(text.length());
                    }
                    result.append(text, copied, localStart).append(MASK);
                    copied = domainEnd;
                    runStart = domainEnd;
                    i = domainEnd;
                    continue;
                }
                // Not an address: the '@' ends the run; a "%40" is part of a longer local part, as in ab%40cd@x.com.
                if (at == 1) {
                    runStart = i + 1;
                }
                i += at;
                continue;
            }
            if (!isLocalPartCharacter(character)) {
                runStart = i + 1;
            }
            i++;
        }
        if (result == null) {
            return text;
        }
        return result.append(text, copied, text.length()).toString();
    }

    private static boolean isLocalPartCharacter(char character) {
        return isAsciiLetterOrDigit(character) || "._%+-".indexOf(character) >= 0;
    }

    private static boolean isAsciiLetterOrDigit(char character) {
        return character < 128 && Character.isLetterOrDigit(character);
    }

    private static boolean isAsciiLetter(char character) {
        return character < 128 && Character.isLetter(character);
    }

    /*
     * The end of the domain that starts at start, or -1: labels of letters, digits and '-' split by '.', the last one
     * used being the top-level domain, whose leading letters (at least two) end the address.
     */
    private static int domainEnd(String text, int start) {
        int end = -1;
        int labelStart = start;
        for (int labels = 0; labels < MAX_LABELS && labelStart < text.length(); labels++) {
            int labelEnd = labelStart;
            while (labelEnd < text.length() && labelEnd - labelStart < MAX_LABEL_LENGTH
                    && (isAsciiLetterOrDigit(text.charAt(labelEnd)) || text.charAt(labelEnd) == '-')) {
                labelEnd++;
            }
            if (labelEnd == labelStart) {
                break;
            }
            if (labels > 0) {
                int letters = labelStart;
                while (letters < labelEnd && isAsciiLetter(text.charAt(letters))) {
                    letters++;
                }
                if (letters - labelStart >= 2) {
                    end = letters;
                }
            }
            if (labelEnd >= text.length() || text.charAt(labelEnd) != '.') {
                break;
            }
            labelStart = labelEnd + 1;
        }
        return end;
    }

    private static boolean isClosingDelimiter(char character) {
        return character == ',' || character == '}' || character == ']';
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
