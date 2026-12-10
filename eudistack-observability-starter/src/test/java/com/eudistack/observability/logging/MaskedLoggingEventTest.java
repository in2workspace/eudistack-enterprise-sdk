package com.eudistack.observability.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;

class MaskedLoggingEventTest {

    @Test
    void messageAndFormattedMessage_areMaskedOnce() {
        // Arrange: review round 3, W7: the OTLP appender reads both, and each masked the message again.
        Logger logger = new LoggerContext().getLogger("test");
        LoggingEvent event = new LoggingEvent(Logger.class.getName(), logger, Level.INFO,
                "user {} password={}", null, new Object[] {"ana@example.es", "hunter2"});
        MaskedLoggingEvent masked = new MaskedLoggingEvent(event);

        // Act
        String message = masked.getMessage();
        String formatted = masked.getFormattedMessage();

        // Assert
        assertThat(message).isEqualTo("user *** password=***");
        assertThat(formatted).isSameAs(message);
    }
}
