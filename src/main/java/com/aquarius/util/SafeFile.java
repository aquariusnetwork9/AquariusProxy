package com.aquarius.util;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class SafeFile {
    private static final boolean WINDOWS = File.separatorChar == '\\';

    private SafeFile() {}

    @FunctionalInterface
    public interface Content {
        void write(Writer out) throws IOException;
    }

    /** Replaces the file in one go: if the bot is killed or the power fails in between, the old one is still there. */
    public static void write(File file, Content content) throws IOException {
        Path target = file.exists() ? file.toPath().toRealPath() : file.toPath().toAbsolutePath();
        Path temp = target.resolveSibling(target.getFileName() + ".tmp");
        try (var out = new FileOutputStream(temp.toFile()); var writer = new OutputStreamWriter(out, Charset.defaultCharset())) {
            content.write(writer);
            writer.flush();
            out.getFD().sync();
        }
        if (!WINDOWS && Files.exists(target)) Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(target));
        // Windows refuses while another program reads the file
        for (int tries = WINDOWS ? 20 : 1; tries > 0; tries--) {
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (IOException e) {
                if (tries > 1) Wait.waitMs(25);
            }
        }
        // a single file mounted into a container can only be written in place
        try (var out = Files.newOutputStream(target)) {
            Files.copy(temp, out);
        }
        Files.delete(temp);
    }
}
