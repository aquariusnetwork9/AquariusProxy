package com.aquarius.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public class SafeFileTest {
    @TempDir Path dir;

    @Test
    public void aReaderNeverSeesAHalfWrittenFile() throws Exception {
        var file = dir.resolve("config.json");
        SafeFile.write(file.toFile(), w -> w.write("[" + "x".repeat(200_000) + "]"));
        var stop = new AtomicBoolean();
        var bad = new AtomicInteger();
        var reads = new AtomicInteger();
        var reader = Thread.ofPlatform().start(() -> {
            while (!stop.get()) {
                try {
                    var s = Files.readString(file);
                    reads.incrementAndGet();
                    if (!s.startsWith("[") || !s.endsWith("]")) bad.incrementAndGet();
                } catch (IOException ignored) { }
                Wait.waitMs(3);
            }
        });
        for (int i = 0; i < 100; i++) SafeFile.write(file.toFile(), w -> {
            w.write("[");
            for (int k = 0; k < 200; k++) w.write("y".repeat(1000));
            w.write("]");
        });
        stop.set(true);
        reader.join();
        assertTrue(reads.get() > 0);
        assertEquals(0, bad.get());
        try (var l = Files.list(dir)) { assertEquals(1, l.count()); }
    }

    @Test
    public void itIsWrittenWhileAnotherProgramHasItOpen() throws Exception {
        var file = dir.resolve("config.json").toFile();
        SafeFile.write(file, w -> w.write("old"));
        try (var in = new FileInputStream(file)) {
            in.read();
            SafeFile.write(file, w -> w.write("new"));
        }
        assertEquals("new", Files.readString(file.toPath()));
    }

    @Test
    public void ifWritingFailsTheOldFileStays() throws Exception {
        var file = dir.resolve("config.json").toFile();
        SafeFile.write(file, w -> w.write("old"));
        assertThrows(IOException.class, () -> SafeFile.write(file, w -> {
            w.write("ne");
            throw new IOException("disk full");
        }));
        assertEquals("old", Files.readString(file.toPath()));
    }
}
