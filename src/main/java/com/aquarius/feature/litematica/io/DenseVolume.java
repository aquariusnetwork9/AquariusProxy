package com.aquarius.feature.litematica.io;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class DenseVolume extends Volume {
    private final int bits;
    private final long mask;
    private final long[] data;

    public DenseVolume(String name, int sizeX, int sizeY, int sizeZ, int dataVersion, List<String> palette) {
        super(name, sizeX, sizeY, sizeZ, dataVersion, palette);
        this.bits = Math.max(1, 32 - Integer.numberOfLeadingZeros(Math.max(1, palette.size() - 1)));
        this.mask = (1L << bits) - 1;
        long cells = (long) sizeX * sizeY * sizeZ;
        int perLong = 64 / bits;
        this.data = new long[(int) ((cells + perLong - 1) / perLong)];
    }

    private long index(int x, int y, int z) {
        return ((long) y * sizeZ + z) * sizeX + x;
    }

    @Override
    public int get(int x, int y, int z) {
        long i = index(x, y, z);
        int perLong = 64 / bits;
        return (int) ((data[(int) (i / perLong)] >>> ((i % perLong) * bits)) & mask);
    }

    public void set(int x, int y, int z, int id) {
        long i = index(x, y, z);
        int perLong = 64 / bits;
        int w = (int) (i / perLong);
        int s = (int) ((i % perLong) * bits);
        data[w] = (data[w] & ~(mask << s)) | ((id & mask) << s);
    }

    public static final class PaletteBuilder {
        public final List<String> list = new ArrayList<>();
        private final Map<String, Integer> ids = new HashMap<>();

        public PaletteBuilder() {
            id(AIR);
        }

        public int id(String state) {
            return ids.computeIfAbsent(state, s -> {
                list.add(s);
                return list.size() - 1;
            });
        }
    }
}
