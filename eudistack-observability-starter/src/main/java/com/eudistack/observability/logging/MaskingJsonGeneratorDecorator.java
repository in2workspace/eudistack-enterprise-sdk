package com.eudistack.observability.logging;

import com.eudistack.observability.PersonalDataMask;

import net.logstash.logback.mask.ValueMasker;
import tools.jackson.core.TokenStreamContext;

/**
 * Masks every scalar value of the JSON line before it is written: message, MDC fields, arguments and stack trace
 * (design AD-5). A field whose name is a secret key, such as {@code kv("otp", 123456)}, is masked whole whatever its
 * type; any other number or boolean is masked as its text and keeps its type when the mask leaves it unchanged, as on
 * the OTLP record ({@link MaskedLoggingEvent}). The encoder's own {@value #TIMESTAMP} is not masked: its nanoseconds
 * are not a colegiado.
 */
public class MaskingJsonGeneratorDecorator extends net.logstash.logback.mask.MaskingJsonGeneratorDecorator {

    static final String TIMESTAMP = "@timestamp";

    public MaskingJsonGeneratorDecorator() {
        addValueMasker(new PersonalDataValueMasker());
    }

    static final class PersonalDataValueMasker implements ValueMasker {

        @Override
        public Object mask(TokenStreamContext context, Object value) {
            if (!(value instanceof String || value instanceof Number || value instanceof Boolean)) {
                return null;
            }
            String name = context == null ? null : context.currentName();
            if (TIMESTAMP.equals(name)) {
                return null;
            }
            String original = value.toString();
            String masked = PersonalDataMask.apply(name, original);
            // null means "leave the value as it is".
            return masked.equals(original) ? null : masked;
        }
    }
}
