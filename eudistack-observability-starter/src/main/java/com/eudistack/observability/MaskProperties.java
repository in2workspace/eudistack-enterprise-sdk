package com.eudistack.observability;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The patterns a service adds to the base of {@link PersonalDataMask} (design AD-5 and §6). There is no property to
 * remove a base pattern. A pattern that does not compile stops the startup, naming the property and its index
 * (ac.md ES-02).
 *
 * @param extraPatterns regular expressions whose matches are masked after the base patterns
 */
@ConfigurationProperties(prefix = MaskProperties.PREFIX)
public record MaskProperties(List<String> extraPatterns) {

    public static final String PREFIX = "eudistack.observability.mask";

    public MaskProperties {
        extraPatterns = extraPatterns == null ? List.of() : List.copyOf(extraPatterns);
        compile(extraPatterns);
    }

    /**
     * Hands the extra patterns to {@link PersonalDataMask}. Lines logged before the context starts get the base
     * patterns only.
     */
    public void apply() {
        PersonalDataMask.extraPatterns(compiled());
    }

    /** The extra patterns, compiled. */
    public List<Pattern> compiled() {
        return compile(extraPatterns);
    }

    private static List<Pattern> compile(List<String> patterns) {
        List<Pattern> compiled = new ArrayList<>(patterns.size());
        for (int index = 0; index < patterns.size(); index++) {
            String pattern = patterns.get(index);
            if (pattern == null || pattern.isBlank()) {
                throw invalid(index, "is empty", null);
            }
            try {
                compiled.add(Pattern.compile(pattern));
            } catch (PatternSyntaxException e) {
                throw invalid(index, "is not a valid regular expression: " + e.getDescription(), e);
            }
        }
        return compiled;
    }

    private static IllegalArgumentException invalid(int index, String reason, Exception cause) {
        return new IllegalArgumentException(PREFIX + ".extra-patterns[" + index + "] " + reason, cause);
    }
}
