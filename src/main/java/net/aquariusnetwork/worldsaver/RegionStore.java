package net.aquariusnetwork.worldsaver;

import com.viaversion.nbt.io.NBTIO;
import com.viaversion.nbt.limiter.TagLimiter;
import com.viaversion.nbt.tag.CompoundTag;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

public final class RegionStore {
    private static final int SECTOR = 4096;

    private RegionStore() {
    }

    public static Path regionFile(Path regionDir, int cx, int cz) {
        return regionDir.resolve("r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
    }

    public static CompoundTag read(Path regionDir, int cx, int cz) throws IOException {
        Path file = regionFile(regionDir, cx, cz);
        if (!Files.exists(file)) return null;
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            if (raf.length() < 2L * SECTOR) return null;
            int slot = (cx & 31) + (cz & 31) * 32;
            raf.seek(slot * 4L);
            int loc = raf.readInt();
            int offset = loc >>> 8;
            if (offset == 0) return null;
            raf.seek((long) offset * SECTOR);
            int length = raf.readInt();
            if (length <= 1) return null;
            int type = raf.readUnsignedByte();
            byte[] payload = new byte[length - 1];
            raf.readFully(payload);
            InputStream in = switch (type) {
                case 1 -> new GZIPInputStream(new ByteArrayInputStream(payload));
                case 2 -> new InflaterInputStream(new ByteArrayInputStream(payload));
                case 3 -> new ByteArrayInputStream(payload);
                default -> null;
            };
            if (in == null) return null;
            try (DataInputStream din = new DataInputStream(in)) {
                return NBTIO.readTag(din, TagLimiter.noop(), true, CompoundTag.class);
            }
        }
    }

    public static boolean write(Path regionDir, int cx, int cz, CompoundTag chunk) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(16384);
        try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
            NBTIO.writeTag(out, chunk, "");
        }
        byte[] payload = bytes.toByteArray();
        int sectors = (payload.length + 5 + SECTOR - 1) / SECTOR;
        if (sectors > 255) return false;

        Files.createDirectories(regionDir);
        Path file = regionFile(regionDir, cx, cz);
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            if (raf.length() < 2L * SECTOR) {
                raf.setLength(2L * SECTOR);
            }
            int slot = (cx & 31) + (cz & 31) * 32;
            raf.seek(slot * 4L);
            int loc = raf.readInt();
            int offset = loc >>> 8;
            int count = loc & 0xFF;
            if (offset < 2 || count < sectors) {
                offset = (int) ((raf.length() + SECTOR - 1) / SECTOR);
            }
            raf.seek((long) offset * SECTOR);
            raf.writeInt(payload.length + 1);
            raf.writeByte(2);
            raf.write(payload);
            long end = (long) (offset + sectors) * SECTOR;
            if (raf.length() < end) raf.setLength(end);
            raf.seek(slot * 4L);
            raf.writeInt(offset << 8 | sectors);
            raf.seek(SECTOR + slot * 4L);
            raf.writeInt((int) (System.currentTimeMillis() / 1000L));
        }
        return true;
    }
}
