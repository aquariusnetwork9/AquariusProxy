package com.aquariusnetwork.sentry.core;

import com.aquariusnetwork.sentry.SentryPlugin;

public final class Log {
    private Log() {}

    public static void info(String s) {
        if (SentryPlugin.LOG != null) SentryPlugin.LOG.info(s);
    }

    public static void warn(String s) {
        if (SentryPlugin.LOG != null) SentryPlugin.LOG.warn(s);
    }

    public static void error(String s, Throwable t) {
        if (SentryPlugin.LOG != null) SentryPlugin.LOG.error(s, t);
    }
}
