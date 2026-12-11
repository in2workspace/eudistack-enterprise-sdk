package com.eudistack.observability.logging;

import com.eudistack.observability.PersonalDataMask;

import net.logstash.logback.mask.FieldMasker;
import net.logstash.logback.mask.ValueMasker;
import tools.jackson.core.TokenStreamContext;

/**
 * Masks every scalar value of the JSON line before it is written: message, MDC fields, arguments and stack trace
 * (design AD-5). A field whose name is a secret key, such as {@code kv("otp", 123456)}, is written as {@code "***"}
 * whatever it holds: a number, a boolean, a list, a map or a {@code byte[]} (review EUD-379 W2), as on the OTLP record
 * ({@link MaskedLoggingEvent}). Any other number or boolean is masked as its text and keeps its type when the mask
 * leaves it unchanged. The encoder's own {@value #TIMESTAMP} is not masked: its nanoseconds
 * are not a colegiado.
 */
public class MaskingJsonGeneratorDecorator extends net.logstash.logback.mask.MaskingJsonGeneratorDecorator {

    static final String TIMESTAMP = "@timestamp";

    public MaskingJsonGeneratorDecorator() {
        addFieldMasker(new SecretKeyFieldMasker());
        addValueMasker(new PersonalDataValueMasker());
    }

    /* The whole value of a secret key, also an object, an array or a binary, which the value masker never sees whole. */
    static final class SecretKeyFieldMasker implements FieldMasker {

        @Override
        public Object mask(TokenStreamContext context) {
            return context != null && PersonalDataMask.isSecretKey(context.currentName()) ? PersonalDataMask.MASK : null;
        }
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
