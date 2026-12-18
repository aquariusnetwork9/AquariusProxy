package net.aquariusnetwork.worldsaver;

import com.viaversion.nbt.io.MNBTIO;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.LongArrayTag;
import com.viaversion.nbt.tag.StringTag;
import com.viaversion.nbt.tag.Tag;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.BitStorage;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.ChunkSection;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.DataPalette;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockEntityInfo;

import java.util.Locale;

public final class ChunkEncoder {
    private final GameData data;

    public ChunkEncoder(GameData data) {
        this.data = data;
    }

    public static long blockKey(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | ((long) y & 0xFFFL);
    }

    public boolean isEmpty(ChunkSnapshot s) {
        for (ChunkSection section : s.sections()) {
            if (section != null && section.getBlockCount() > 0) return false;
        }
        return s.blockEntities().isEmpty();
    }

    public CompoundTag encode(ChunkSnapshot s) {
        CompoundTag root = new CompoundTag();
        root.putInt("DataVersion", data.dataVersion);
        root.putInt("xPos", s.x());
        root.putInt("zPos", s.z());
        root.putInt("yPos", s.minSection());
        root.putString("Status", "minecraft:full");
        root.putLong("LastUpdate", 0L);
        root.putLong("InhabitedTime", 0L);
        root.putByte("isLightOn", (byte) 0);

        ListTag<CompoundTag> sections = new ListTag<>(CompoundTag.class);
        ChunkSection[] arr = s.sections();
        for (int i = 0; i < arr.length; i++) {
            CompoundTag sec = new CompoundTag();
            sec.putByte("Y", (byte) (s.minSection() + i));
            sec.put("block_states", blockStates(arr[i]));
            sec.put("biomes", biomes(arr[i], s.registries()));
            sections.add(sec);
        }
        root.put("sections", sections);

        ItemEncoder items = new ItemEncoder(data, s.registries());
        ListTag<CompoundTag> blockEntities = new ListTag<>(CompoundTag.class);
        for (BlockEntityInfo info : s.blockEntities()) {
            CompoundTag be = blockEntity(s, info, items);
            if (be != null) blockEntities.add(be);
        }
        root.put("block_entities", blockEntities);

        CompoundTag structures = new CompoundTag();
        structures.put("References", new CompoundTag());
        structures.put("starts", new CompoundTag());
        root.put("structures", structures);
        return root;
    }

    private CompoundTag blockEntity(ChunkSnapshot s, BlockEntityInfo info, ItemEncoder items) {
        if (info.getType() == null) return null;
        String id = "minecraft:" + info.getType().name().toLowerCase(Locale.ROOT);
        if (!data.isBlockEntityType(id)) return null;
        CompoundTag be = null;
        if (info.getNbt() != null) {
            Tag t = MNBTIO.read(info.getNbt());
            if (t instanceof CompoundTag c) be = c.copy();
        }
        if (be == null) be = new CompoundTag();
        int x = (s.x() << 4) + (info.getX() & 15);
        int z = (s.z() << 4) + (info.getZ() & 15);
        int y = info.getY();
        be.putString("id", id);
        be.putInt("x", x);
        be.putInt("y", y);
        be.putInt("z", z);
        be.putByte("keepPacked", (byte) 0);
        ItemStack[] contents = s.containers().get(blockKey(x, y, z));
        if (contents != null) be.put("Items", items.encodeSlots(contents));
        return be;
    }

    private CompoundTag blockStates(ChunkSection section) {
        int[] values = new int[4096];
        Int2IntOpenHashMap index = new Int2IntOpenHashMap();
        index.defaultReturnValue(-1);
        IntArrayList palette = new IntArrayList();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int state = section == null ? 0 : data.sanitizeState(section.getBlock(x, y, z));
                    int i = index.get(state);
                    if (i < 0) {
                        i = palette.size();
                        index.put(state, i);
                        palette.add(state);
                    }
                    values[(y << 8) | (z << 4) | x] = i;
                }
            }
        }
        CompoundTag out = new CompoundTag();
        out.put("palette", blockPalette(palette));
        if (palette.size() > 1) {
            int bits = Math.max(4, ceilLog2(palette.size()));
            out.put("data", new LongArrayTag(pack(values, bits)));
        }
        return out;
    }

    private ListTag<? extends Tag> blockPalette(IntArrayList palette) {
        boolean anyProps = false;
        for (int i = 0; i < palette.size(); i++) {
            if (data.hasProperties(palette.getInt(i))) { anyProps = true; break; }
        }
        if (data.modern && !anyProps) {
            ListTag<StringTag> list = new ListTag<>(StringTag.class);
            for (int i = 0; i < palette.size(); i++) list.add((StringTag) data.paletteEntry(palette.getInt(i)));
            return list;
        }
        ListTag<CompoundTag> list = new ListTag<>(CompoundTag.class);
        for (int i = 0; i < palette.size(); i++) {
            Tag entry = data.paletteEntry(palette.getInt(i));
            if (entry instanceof CompoundTag c) {
                list.add(c);
            } else {
                CompoundTag wrap = new CompoundTag();
                wrap.put("", entry);
                list.add(wrap);
            }
        }
        return list;
    }

    private CompoundTag biomes(ChunkSection section, ServerRegistries registries) {
        int[] values = new int[64];
        Int2IntOpenHashMap index = new Int2IntOpenHashMap();
        index.defaultReturnValue(-1);
        IntArrayList palette = new IntArrayList();
        for (int y = 0; y < 4; y++) {
            for (int z = 0; z < 4; z++) {
                for (int x = 0; x < 4; x++) {
                    int biome = section == null ? 0 : biomeAt(section.getBiomeData(), (y << 4) | (z << 2) | x);
                    int i = index.get(biome);
                    if (i < 0) {
                        i = palette.size();
                        index.put(biome, i);
                        palette.add(biome);
                    }
                    values[(y << 4) | (z << 2) | x] = i;
                }
            }
        }
        ListTag<StringTag> names = new ListTag<>(StringTag.class);
        for (int i = 0; i < palette.size(); i++) names.add(new StringTag(registries.biome(palette.getInt(i))));
        CompoundTag out = new CompoundTag();
        out.put("palette", names);
        if (palette.size() > 1) out.put("data", new LongArrayTag(pack(values, ceilLog2(palette.size()))));
        return out;
    }

    private static int biomeAt(DataPalette palette, int index) {
        if (palette == null) return 0;
        BitStorage storage = palette.getStorage();
        return palette.getPalette().idToState(storage == null ? 0 : storage.get(index));
    }

    static int ceilLog2(int n) {
        return 32 - Integer.numberOfLeadingZeros(n - 1);
    }

    static long[] pack(int[] values, int bits) {
        int perLong = 64 / bits;
        long[] out = new long[(values.length + perLong - 1) / perLong];
        long mask = (1L << bits) - 1;
        for (int i = 0; i < values.length; i++) {
            int cell = i / perLong;
            int shift = (i % perLong) * bits;
            out[cell] |= (values[i] & mask) << shift;
        }
        return out;
    }
}
