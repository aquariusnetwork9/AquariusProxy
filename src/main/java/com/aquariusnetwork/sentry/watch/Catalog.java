package com.aquariusnetwork.sentry.watch;

import com.aquariusnetwork.sentry.core.Hub;
import com.aquariusnetwork.sentry.core.Log;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Things reported once ever (per server): signs, heads, banners, spawners, portals, chunk eras.
 * Stored as one key per line in plugins/AquariusSentry/catalog/&lt;server&gt;.txt. Worker thread only.
 */
public final class Catalog {
    private final Set<String> keys = new HashSet<>();
    private Path file;
    private BufferedWriter writer;

    public void open(String server) {
        close();
        keys.clear();
        file = Hub.DATA_DIR.resolve("catalog").resolve(server + ".txt");
        try {
            Files.createDirectories(file.getParent());
            if (Files.exists(file)) {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                keys.addAll(lines);
            }
            writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            Log.warn("Could not open catalog " + file + ": " + e.getMessage());
        }
    }

    /** True the first time a key is seen (and records it). */
    public boolean add(String key) {
        if (!keys.add(key)) return false;
        try {
            if (writer != null) {
                writer.write(key.replace('\n', ' '));
                writer.newLine();
            }
        } catch (IOException ignored) {
        }
        return true;
    }

    public int size() {
        return keys.size();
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
}
