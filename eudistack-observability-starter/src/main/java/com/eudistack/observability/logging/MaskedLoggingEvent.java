package com.eudistack.observability.logging;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.eudistack.observability.PersonalDataMask;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.LoggerContextVO;
import org.slf4j.Marker;
import org.slf4j.event.KeyValuePair;

/**
 * A logging event with the message, the MDC, the key-value pairs and the exception masked. The arguments are emptied,
 * so nothing downstream renders the original from the template and its arguments. The message is masked once, on
 * first read: an appender reads it as the message and as the formatted message.
 */
class MaskedLoggingEvent implements ILoggingEvent {

    private final ILoggingEvent delegate;
    private final IThrowableProxy throwable;
    private String message;

    MaskedLoggingEvent(ILoggingEvent delegate) {
        this.delegate = delegate;
        this.throwable = MaskedThrowableProxy.of(delegate.getThrowableProxy());
    }

    @Override
    public String getMessage() {
        return getFormattedMessage();
    }

    @Override
    public String getFormattedMessage() {
        // A race between two threads masks twice and both get the same text: no lock needed.
        String masked = message;
        if (masked == null) {
            masked = PersonalDataMask.apply(delegate.getFormattedMessage());
            message = masked;
        }
        return masked;
    }

    @Override
    public Object[] getArgumentArray() {
        return new Object[0];
    }

    @Override
    public Map<String, String> getMDCPropertyMap() {
        return mask(delegate.getMDCPropertyMap());
    }

    @Override
    public Map<String, String> getMdc() {
        return getMDCPropertyMap();
    }

    @Override
    public List<KeyValuePair> getKeyValuePairs() {
        List<KeyValuePair> pairs = delegate.getKeyValuePairs();
        if (pairs == null) {
            return List.of();
        }
        return pairs.stream().map(MaskedLoggingEvent::mask).toList();
    }

    @Override
    public IThrowableProxy getThrowableProxy() {
        return throwable;
    }

    @Override
    public String getThreadName() {
        return delegate.getThreadName();
    }

    @Override
    public Level getLevel() {
        return delegate.getLevel();
    }

    @Override
    public String getLoggerName() {
        return delegate.getLoggerName();
    }

    @Override
    public LoggerContextVO getLoggerContextVO() {
        return delegate.getLoggerContextVO();
    }

    @Override
    public StackTraceElement[] getCallerData() {
        return delegate.getCallerData();
    }

    @Override
    public boolean hasCallerData() {
        return delegate.hasCallerData();
    }

    @Override
    public List<Marker> getMarkerList() {
        return delegate.getMarkerList();
    }

    @Override
    public long getTimeStamp() {
        return delegate.getTimeStamp();
    }

    @Override
    public int getNanoseconds() {
        return delegate.getNanoseconds();
    }

    @Override
    public long getSequenceNumber() {
        return delegate.getSequenceNumber();
    }

    @Override
    public void prepareForDeferredProcessing() {
        delegate.prepareForDeferredProcessing();
    }

    private static Map<String, String> mask(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, String> masked = new LinkedHashMap<>();
        source.forEach((key, value) -> masked.put(key, PersonalDataMask.apply(key, value)));
        return masked;
    }

    // A number or a boolean keeps its type when the mask leaves it unchanged; an OTP is masked by its key.
    private static KeyValuePair mask(KeyValuePair pair) {
        if (pair.value == null) {
            return pair;
        }
        String text = pair.value.toString();
        String masked = PersonalDataMask.apply(pair.key, text);
        boolean keepsType = (pair.value instanceof Number || pair.value instanceof Boolean) && masked.equals(text);
        return new KeyValuePair(pair.key, keepsType ? pair.value : masked);
    }
}
