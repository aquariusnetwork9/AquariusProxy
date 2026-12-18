package net.aquariusnetwork.worldsaver;

import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.IntArrayTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.Tag;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class Saver {
    private final GameData data;
    private final ChunkEncoder encoder;
    private final ComponentLogger log;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "WorldSaver");
        t.setDaemon(true);
        return t;
    });
    final AtomicLong chunksWritten = new AtomicLong();
    final AtomicLong chunksFailed = new AtomicLong();
    final AtomicLong pending = new AtomicLong();
    final AtomicLong enderChestsSaved = new AtomicLong();
    private volatile String lastError = null;

    public Saver(GameData data, ComponentLogger log) {
        this.data = data;
        this.encoder = new ChunkEncoder(data);
        this.log = log;
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown, "WorldSaver-shutdown"));
    }

    public String lastError() {
        return lastError;
    }

    public void submit(Path world, String levelName, List<ChunkSnapshot> chunks, int[] spawn, String spawnDimension, WorldSaverConfig config) {
        if (chunks.isEmpty()) return;
        pending.addAndGet(chunks.size());
        boolean skipEmpty = config.skipEmptyChunks;
        boolean safeRules = config.safeGameRules;
        executor.execute(() -> {
            try {
                WorldFiles.ensure(world, levelName, data, spawn, spawnDimension, safeRules);
            } catch (Exception e) {
                lastError = e.toString();
                log.error("Could not write level files for {}", world, e);
            }
            for (ChunkSnapshot s : chunks) {
                try {
                    if (skipEmpty && encoder.isEmpty(s)) continue;
                    write(world, s);
                    chunksWritten.incrementAndGet();
                } catch (Exception e) {
                    chunksFailed.incrementAndGet();
                    lastError = e.toString();
                    log.warn("Skipping chunk {},{} in {}: {}", s.x(), s.z(), s.dimension(), e.toString());
                } finally {
                    pending.decrementAndGet();
                }
            }
        });
    }

    public void saveEnderChest(Path world, String owner, UUID id, ItemStack[] items, ServerRegistries registries) {
        executor.execute(() -> {
            try {
                CompoundTag root = new CompoundTag();
                root.putInt("DataVersion", data.dataVersion);
                root.putString("Name", owner);
                if (id != null) {
                    long hi = id.getMostSignificantBits();
                    long lo = id.getLeastSignificantBits();
                    root.put("UUID", new IntArrayTag(new int[]{(int) (hi >> 32), (int) hi, (int) (lo >> 32), (int) lo}));
                }
                root.putLong("LastUpdate", System.currentTimeMillis());
                root.put("EnderItems", new ItemEncoder(data, registries).encodeSlots(items));
                Path dir = world.resolve("ender_chests");
                Files.createDirectories(dir);
                WorldFiles.writeGzip(dir.resolve(WorldSaverModule.sanitize(owner) + ".dat"), root);
                enderChestsSaved.incrementAndGet();
            } catch (Exception e) {
                lastError = e.toString();
                log.warn("Could not save ender chest for {}: {}", owner, e.toString());
            }
        });
    }

    private void write(Path world, ChunkSnapshot s) throws Exception {
        Path regionDir = WorldFiles.regionDir(world, s.dimension(), data);
        CompoundTag tag = encoder.encode(s);
        CompoundTag old = RegionStore.read(regionDir, s.x(), s.z());
        if (old != null) keepOldContents(old, tag);
        if (!RegionStore.write(regionDir, s.x(), s.z(), tag)) {
            throw new IllegalStateException("chunk too large");
        }
    }

    private static void keepOldContents(CompoundTag old, CompoundTag fresh) {
        ListTag<?> oldList = old.getListTag("block_entities");
        ListTag<?> newList = fresh.getListTag("block_entities");
        if (oldList == null || newList == null) return;
        Map<String, CompoundTag> byPos = new HashMap<>();
        for (Tag t : oldList.getValue()) {
            if (t instanceof CompoundTag c && c.contains("Items")) byPos.put(posKey(c), c);
        }
        if (byPos.isEmpty()) return;
        for (Tag t : newList.getValue()) {
            if (!(t instanceof CompoundTag c) || c.contains("Items")) continue;
            CompoundTag prev = byPos.get(posKey(c));
            if (prev != null && prev.getString("id", "").equals(c.getString("id", ""))) {
                c.put("Items", prev.get("Items"));
            }
        }
    }

    private static String posKey(CompoundTag c) {
        return c.getInt("x") + "," + c.getInt("y") + "," + c.getInt("z");
    }

    public void shutdown() {
        executor.shutdown();
        try {
            executor.awaitTermination(30, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
