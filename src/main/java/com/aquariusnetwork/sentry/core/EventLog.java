package com.aquariusnetwork.sentry.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.function.Predicate;

/**
 * Daily JSON-lines files at plugins/AquariusSentry/logs/YYYY-MM-DD.jsonl (UTC dates), plus an in-memory
 * buffer of the latest events for the sentry commands. Only touched from the sentry worker thread, except
 * {@link #recent}, which is synchronized.
 */
public final class EventLog {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private static final int RECENT_MAX = 2000;

    private final Path dir;
    private final ArrayDeque<SentryEvent> recent = new ArrayDeque<>();
    private BufferedWriter writer;
    private LocalDate day;
    private long written;

    public EventLog(Path dir) {
        this.dir = dir;
    }

    public void write(SentryEvent e) {
        synchronized (recent) {
            recent.addLast(e);
            while (recent.size() > RECENT_MAX) recent.removeFirst();
        }
        try {
            LocalDate today = LocalDate.now(ZoneOffset.UTC);
            if (writer == null || !today.equals(day)) {
                close();
                Files.createDirectories(dir);
                writer = Files.newBufferedWriter(dir.resolve(today + ".jsonl"), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                day = today;
            }
            writer.write(GSON.toJson(e.toMap()));
            writer.newLine();
            written++;
        } catch (IOException ex) {
            Log.warn("Could not write event log: " + ex.getMessage());
        }
    }

    public void flush() {
        try {
            if (writer != null) writer.flush();
        } catch (IOException ignored) {
        }
    }

    public void close() {
        try {
            if (writer != null) writer.close();
        } catch (IOException ignored) {
        }
        writer = null;
    }

    public long written() {
        return written;
    }

    /** Newest first. */
    public List<SentryEvent> recent(int max, Predicate<SentryEvent> filter) {
        List<SentryEvent> out = new ArrayList<>();
        synchronized (recent) {
            Iterator<SentryEvent> it = recent.descendingIterator();
            while (it.hasNext() && out.size() < max) {
                SentryEvent e = it.next();
                if (filter.test(e)) out.add(e);
            }
        }
        return out;
    }

    public List<SentryEvent> recentOldestFirst(int max, Predicate<SentryEvent> filter) {
        List<SentryEvent> l = recent(max, filter);
        Collections.reverse(l);
        return l;
    }
}
