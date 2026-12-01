package com.eudistack.observability.logging;

import com.eudistack.observability.PersonalDataMask;

import net.logstash.logback.mask.ValueMasker;
import tools.jackson.core.TokenStreamContext;

/**
 * Masks every string value of the JSON line before it is written: message, MDC fields, arguments and stack trace
 * (design AD-5). A field whose name is a secret key, such as an MDC entry {@code otp}, is masked whole.
 */
public class MaskingJsonGeneratorDecorator extends net.logstash.logback.mask.MaskingJsonGeneratorDecorator {

    public MaskingJsonGeneratorDecorator() {
        addValueMasker(new PersonalDataValueMasker());
    }

    static final class PersonalDataValueMasker implements ValueMasker {

        @Override
        public Object mask(TokenStreamContext context, Object value) {
            if (!(value instanceof String original)) {
                return null;
            }
            String masked = PersonalDataMask.apply(context == null ? null : context.currentName(), original);
            // null means "leave the value as it is".
            return masked.equals(original) ? null : masked;
        }
    }
}
