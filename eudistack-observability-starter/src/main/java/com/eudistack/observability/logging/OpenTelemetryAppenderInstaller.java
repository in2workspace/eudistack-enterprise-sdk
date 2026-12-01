package com.eudistack.observability.logging;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import org.slf4j.ILoggerFactory;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;

/**
 * Connects the OTLP appender of {@code eudistack-logback-base.xml} to the OpenTelemetry SDK of the context. Logback
 * starts before Spring: until this runs, the appender keeps the (masked) events in its buffer and, past its limit,
 * drops them (design §8). With the log export off, the appender is stopped and detached instead, so the buffer does
 * not hold events that will never leave.
 */
public class OpenTelemetryAppenderInstaller implements InitializingBean {

    private final OpenTelemetry openTelemetry;
    private final boolean exportEnabled;

    public OpenTelemetryAppenderInstaller(OpenTelemetry openTelemetry, boolean exportEnabled) {
        this.openTelemetry = openTelemetry;
        this.exportEnabled = exportEnabled;
    }

    @Override
    public void afterPropertiesSet() {
        if (exportEnabled) {
            OpenTelemetryAppender.install(openTelemetry);
            return;
        }
        ILoggerFactory factory = LoggerFactory.getILoggerFactory();
        if (factory instanceof LoggerContext context) {
            for (Logger logger : context.getLoggerList()) {
                detachOpenTelemetryAppenders(logger);
            }
        }
    }

    private static void detachOpenTelemetryAppenders(Logger logger) {
        List<Appender<ILoggingEvent>> found = new ArrayList<>();
        for (Iterator<Appender<ILoggingEvent>> it = logger.iteratorForAppenders(); it.hasNext();) {
            Appender<ILoggingEvent> appender = it.next();
            if (appender instanceof OpenTelemetryAppender) {
                found.add(appender);
            }
        }
        for (Appender<ILoggingEvent> appender : found) {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
