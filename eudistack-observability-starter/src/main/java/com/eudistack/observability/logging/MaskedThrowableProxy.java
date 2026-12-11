package com.eudistack.observability.logging;

import java.util.Arrays;

import com.eudistack.observability.PersonalDataMask;

import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;

/**
 * An exception with the message of itself, of its causes and of its suppressed exceptions masked; the frames are
 * kept. It is deliberately not a {@code ThrowableProxy}: the OpenTelemetry appender reads the original
 * {@link Throwable} only from that class, and would export it unmasked.
 */
final class MaskedThrowableProxy implements IThrowableProxy {

    private final IThrowableProxy delegate;
    private final IThrowableProxy cause;
    private final IThrowableProxy[] suppressed;

    private MaskedThrowableProxy(IThrowableProxy delegate) {
        this.delegate = delegate;
        // Logback already ends a circular cause chain at the repeated exception.
        this.cause = of(delegate.getCause());
        IThrowableProxy[] source = delegate.getSuppressed();
        this.suppressed = source == null
                ? new IThrowableProxy[0]
                : Arrays.stream(source).map(MaskedThrowableProxy::of).toArray(IThrowableProxy[]::new);
    }

    static IThrowableProxy of(IThrowableProxy source) {
        if (source == null || source instanceof MaskedThrowableProxy) {
            return source;
        }
        return new MaskedThrowableProxy(source);
    }

    @Override
    public String getMessage() {
        return PersonalDataMask.apply(delegate.getMessage());
    }

    @Override
    public String getClassName() {
        return delegate.getClassName();
    }

    @Override
    public StackTraceElementProxy[] getStackTraceElementProxyArray() {
        return delegate.getStackTraceElementProxyArray();
    }

    @Override
    public int getCommonFrames() {
        return delegate.getCommonFrames();
    }

    @Override
    public IThrowableProxy getCause() {
        return cause;
    }

    @Override
    public IThrowableProxy[] getSuppressed() {
        return suppressed.clone();
    }

    @Override
    public boolean isCyclic() {
        return delegate.isCyclic();
    }
}
