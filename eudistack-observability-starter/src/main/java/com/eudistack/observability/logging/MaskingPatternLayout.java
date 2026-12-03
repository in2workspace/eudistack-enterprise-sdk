package com.eudistack.observability.logging;

import com.eudistack.observability.PersonalDataMask;

import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.ILoggingEvent;

/** The text line of the {@code local} profile, masked whole: message, MDC and stack trace (design AD-5). */
public class MaskingPatternLayout extends PatternLayout {

    @Override
    public String doLayout(ILoggingEvent event) {
        return PersonalDataMask.apply(super.doLayout(event));
    }
}
