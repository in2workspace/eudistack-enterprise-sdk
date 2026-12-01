package com.eudistack.observability.logging;

import java.util.ArrayList;
import java.util.List;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import org.slf4j.event.KeyValuePair;

/**
 * The OTLP appender of the platform: the OpenTelemetry appender reads the raw event, so the event is masked before
 * it (design AD-5 and §7). Events logged before {@link OpenTelemetryAppenderInstaller} installs the SDK wait, already
 * masked, in the buffer of the appender (ac.md ES-04).
 *
 * <p>The masked exception is not a {@code ThrowableProxy}, which the appender would skip, so it travels as the
 * key-value pairs {@code exception.type}, {@code exception.message} and {@code exception.stacktrace}; they need
 * {@code captureKeyValuePairAttributes}.
 */
public class MaskingOpenTelemetryAppender extends OpenTelemetryAppender {

    @Override
    protected void append(ILoggingEvent event) {
        super.append(new ExportedEvent(event));
    }

    /** The masked event with its exception as key-value pairs. */
    static final class ExportedEvent extends MaskedLoggingEvent {

        ExportedEvent(ILoggingEvent event) {
            super(event);
        }

        @Override
        public List<KeyValuePair> getKeyValuePairs() {
            List<KeyValuePair> pairs = super.getKeyValuePairs();
            IThrowableProxy exception = getThrowableProxy();
            if (exception == null) {
                return pairs;
            }
            List<KeyValuePair> exported = new ArrayList<>(pairs);
            exported.add(new KeyValuePair("exception.type", exception.getClassName()));
            if (exception.getMessage() != null) {
                exported.add(new KeyValuePair("exception.message", exception.getMessage()));
            }
            exported.add(new KeyValuePair("exception.stacktrace", ThrowableProxyUtil.asString(exception)));
            return exported;
        }
    }
}
