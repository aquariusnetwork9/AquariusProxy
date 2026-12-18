package net.aquariusnetwork.worldsaver;

import com.github.rfresh2.EventConsumer;
import com.aquarius.Proxy;
import com.aquarius.cache.data.chunk.Chunk;
import com.aquarius.cache.data.chunk.ChunkCache;
import com.aquarius.event.client.ClientDisconnectEvent;
import com.aquarius.event.client.ClientTickEvent;
import com.aquarius.module.api.Module;
import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.ClientEventLoopPacketHandler;
import com.aquarius.network.codec.PacketHandler;
import com.aquarius.network.codec.PacketHandlerCodec;
import com.aquarius.network.codec.PacketHandlerStateCodec;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.geysermc.mcprotocollib.auth.GameProfile;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.ChunkSection;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockChangeEntry;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockEntityInfo;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundLoginPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundRespawnPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundStartConfigurationPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerClosePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetContentPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetSlotPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundOpenScreenPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockEntityDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockUpdatePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundForgetLevelChunkPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundLevelChunkWithLightPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundSectionBlocksUpdatePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClosePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundUseItemOnPacket;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;

public class WorldSaverModule extends Module {
    private final WorldSaverConfig config;
    private final GameData data;
    private final Saver saver;
    private final ComponentLogger log;

    private final LongOpenHashSet dirty = new LongOpenHashSet();
    private final Map<String, Long2ObjectOpenHashMap<ItemStack[]>> containers = new HashMap<>();
    private volatile long clickPos;
    private volatile long clickTime;
    private int openId = -1;
    private long openPos;
    private int ticks;
    private boolean openEnder;
    private ItemStack[] enderItems;
    private boolean enderDirty;
    private String sessionWorld;
    final AtomicLong containersCaptured = new AtomicLong();

    public WorldSaverModule(WorldSaverConfig config, GameData data, ComponentLogger log) {
        this.config = config;
        this.data = data;
        this.log = log;
        this.saver = new Saver(data, log);
    }

    public Saver saver() {
        return saver;
    }

    public GameData data() {
        return data;
    }

    @Override
    public boolean enabledSetting() {
        return config.enabled;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            EventConsumer.of(ClientTickEvent.class, e -> onTick()),
            EventConsumer.of(ClientDisconnectEvent.class, 50, e -> flushLoaded())
        );
    }

    @Override
    public void onEnable() {
        sessionWorld = null;
        Proxy proxy = Proxy.getInstance();
        ClientSession client = proxy == null ? null : proxy.getClient();
        if (client != null) client.executeInEventLoop(this::markAllLoaded);
    }

    @Override
    public void onDisable() {
        Proxy proxy = Proxy.getInstance();
        ClientSession client = proxy == null ? null : proxy.getClient();
        if (client != null) runOnLoop(client, this::flushLoaded);
    }

    @Override
    public PacketHandlerCodec registerClientPacketHandlerCodec() {
        return PacketHandlerCodec.clientBuilder()
            .setId("world-saver")
            .setPriority(100)
            .state(ProtocolState.GAME, PacketHandlerStateCodec.clientBuilder()
                .inbound(ClientboundLevelChunkWithLightPacket.class, onLoop((p, s) -> markDirty(p.getX(), p.getZ())))
                .inbound(ClientboundForgetLevelChunkPacket.class, onLoop((p, s) -> saveChunk(p.getX(), p.getZ())))
                .inbound(ClientboundBlockUpdatePacket.class, onLoop((p, s) -> markBlock(p.getEntry())))
                .inbound(ClientboundSectionBlocksUpdatePacket.class, onLoop((p, s) -> markDirty(p.getChunkX(), p.getChunkZ())))
                .inbound(ClientboundBlockEntityDataPacket.class, onLoop((p, s) -> markDirty(p.getX() >> 4, p.getZ() >> 4)))
                .inbound(ClientboundRespawnPacket.class, onLoop((p, s) -> flushLoaded()))
                .inbound(ClientboundLoginPacket.class, beforeReset())
                .inbound(ClientboundStartConfigurationPacket.class, beforeReset())
                .inbound(ClientboundOpenScreenPacket.class, onLoop((p, s) -> openScreen(p.getContainerId())))
                .inbound(ClientboundContainerSetContentPacket.class, onLoop((p, s) -> setContent(p.getContainerId(), p.getItems())))
                .inbound(ClientboundContainerSetSlotPacket.class, onLoop((p, s) -> setSlot(p.getContainerId(), p.getSlot(), p.getItem())))
                .inbound(ClientboundContainerClosePacket.class, onLoop((p, s) -> closeContainer()))
                .outbound(ServerboundUseItemOnPacket.class, (p, s) -> {
                    clickPos = ChunkEncoder.blockKey(p.getX(), p.getY(), p.getZ());
                    clickTime = System.currentTimeMillis();
                    return p;
                })
                .outbound(ServerboundContainerClosePacket.class, (p, s) -> {
                    s.executeInEventLoop(this::closeContainer);
                    return p;
                })
                .build())
            .build();
    }

    private static <P extends Packet> ClientEventLoopPacketHandler<P, ClientSession> onLoop(BiConsumer<P, ClientSession> action) {
        return (p, s) -> {
            action.accept(p, s);
            return true;
        };
    }

    private <P extends Packet> PacketHandler<P, ClientSession> beforeReset() {
        return (p, s) -> {
            runOnLoop(s, this::flushLoaded);
            return p;
        };
    }

    private void runOnLoop(ClientSession session, Runnable task) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        session.executeInEventLoop(() -> {
            try {
                task.run();
            } finally {
                done.complete(null);
            }
        });
        try {
            done.get(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("Timed out saving chunks before a world change");
        }
    }

    private boolean capturing() {
        Proxy proxy = Proxy.getInstance();
        if (proxy == null) return false;
        return config.saveInQueue || !proxy.isInQueue();
    }

    private String dimension() {
        Key key = CACHE.getChunkCache().getWorldName();
        return key == null ? "minecraft:overworld" : key.asString();
    }

    private void markDirty(int cx, int cz) {
        if (capturing()) dirty.add(Chunk.chunkPosToLong(cx, cz));
    }

    private void markBlock(BlockChangeEntry entry) {
        markDirty(entry.getX() >> 4, entry.getZ() >> 4);
    }

    private void markAllLoaded() {
        if (!capturing()) return;
        dirty.addAll(CACHE.getChunkCache().getCache().keySet());
    }

    private void onTick() {
        if (++ticks < Math.max(1, config.saveIntervalSeconds) * 20) return;
        ticks = 0;
        flushEnder();
        flushDirty();
    }

    private void flushDirty() {
        if (dirty.isEmpty()) return;
        if (!capturing()) {
            dirty.clear();
            return;
        }
        ChunkCache cache = CACHE.getChunkCache();
        List<ChunkSnapshot> batch = new ArrayList<>();
        ServerRegistries registries = registries();
        String dim = dimension();
        LongIterator it = dirty.iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            Chunk chunk = cache.getCache().get(key);
            if (chunk != null) batch.add(snapshot(chunk, dim, registries));
        }
        dirty.clear();
        submit(batch, dim);
    }

    public void flushLoaded() {
        dirty.clear();
        if (!capturing()) return;
        ChunkCache cache = CACHE.getChunkCache();
        ServerRegistries registries = registries();
        String dim = dimension();
        List<ChunkSnapshot> batch = new ArrayList<>();
        for (Chunk chunk : cache.getCache().values()) batch.add(snapshot(chunk, dim, registries));
        submit(batch, dim);
    }

    private void saveChunk(int cx, int cz) {
        long key = Chunk.chunkPosToLong(cx, cz);
        boolean wasDirty = dirty.remove(key);
        if (!wasDirty || !capturing()) return;
        Chunk chunk = CACHE.getChunkCache().getCache().get(key);
        if (chunk == null) return;
        String dim = dimension();
        submit(List.of(snapshot(chunk, dim, registries())), dim);
    }

    private ServerRegistries registries() {
        try {
            return ServerRegistries.from(CACHE.getRegistriesCache().getRegistryEntries());
        } catch (Exception e) {
            return ServerRegistries.EMPTY;
        }
    }

    private ChunkSnapshot snapshot(Chunk chunk, String dim, ServerRegistries registries) {
        ChunkSection[] src = chunk.getSections();
        ChunkSection[] copy = new ChunkSection[src.length];
        for (int i = 0; i < src.length; i++) copy[i] = src[i] == null ? null : new ChunkSection(src[i]);
        List<BlockEntityInfo> bes;
        synchronized (chunk.getBlockEntities()) {
            bes = new ArrayList<>(chunk.getBlockEntities().size());
            for (BlockEntityInfo b : chunk.getBlockEntities()) {
                bes.add(new BlockEntityInfo(b.getX(), b.getY(), b.getZ(), b.getType(), b.getNbt()));
            }
        }
        Map<Long, ItemStack[]> items = new HashMap<>();
        Long2ObjectOpenHashMap<ItemStack[]> stored = containers.get(dim);
        if (stored != null && !stored.isEmpty()) {
            int bx = chunk.getX() << 4;
            int bz = chunk.getZ() << 4;
            for (BlockEntityInfo b : bes) {
                long key = ChunkEncoder.blockKey(bx + (b.getX() & 15), b.getY(), bz + (b.getZ() & 15));
                ItemStack[] found = stored.get(key);
                if (found != null) items.put(key, found.clone());
            }
        }
        return new ChunkSnapshot(dim, chunk.getX(), chunk.getZ(), chunk.getMinSection(), copy, bes, items, registries);
    }

    private void submit(List<ChunkSnapshot> batch, String dim) {
        if (batch.isEmpty()) return;
        var player = CACHE.getPlayerCache();
        int[] spawn = {(int) Math.floor(player.getX()), (int) Math.floor(player.getY()), (int) Math.floor(player.getZ())};
        saver.submit(worldPath(), worldName(), batch, spawn, dim, config);
    }

    public String worldName() {
        if (sessionWorld != null) return sessionWorld;
        String name = config.worldName;
        if (name == null || name.isBlank()) {
            String address = CONFIG.client.server.address;
            name = (address == null || address.isBlank() ? "world" : address) + "-" + LocalDate.now();
        }
        sessionWorld = sanitize(name);
        return sessionWorld;
    }

    public void resetWorldName() {
        sessionWorld = null;
    }

    public Path worldPath() {
        return Paths.get(config.outputFolder).toAbsolutePath().resolve(worldName());
    }

    static String sanitize(String name) {
        String s = name.replaceAll("[^A-Za-z0-9._ -]", "_").trim();
        while (s.startsWith(".")) s = s.substring(1);
        return s.isEmpty() ? "world" : s;
    }

    private void closeContainer() {
        openId = -1;
        openEnder = false;
        flushEnder();
    }

    private void flushEnder() {
        if (!enderDirty || enderItems == null) return;
        enderDirty = false;
        GameProfile profile = CACHE.getProfileCache().getProfile();
        String owner = profile == null || profile.getName() == null ? "player" : profile.getName();
        UUID id = profile == null ? null : profile.getId();
        saver.saveEnderChest(worldPath(), owner, id, enderItems.clone(), registries());
    }

    private void openScreen(int containerId) {
        openId = -1;
        openEnder = false;
        if (!config.saveContainers || !capturing()) return;
        if (System.currentTimeMillis() - clickTime > 3000) return;
        openId = containerId;
        openPos = clickPos;
    }

    private void setContent(int containerId, ItemStack[] items) {
        if (containerId != openId || containerId <= 0) return;
        int size = items.length - 36;
        if (size <= 0) return;
        ItemStack[] slots = new ItemStack[size];
        System.arraycopy(items, 0, slots, 0, size);
        store(slots);
    }

    private void setSlot(int containerId, int slot, ItemStack item) {
        if (containerId != openId || containerId <= 0) return;
        if (openEnder) {
            if (slot >= 0 && slot < enderItems.length) {
                enderItems[slot] = item;
                enderDirty = true;
            }
            return;
        }
        Long2ObjectOpenHashMap<ItemStack[]> stored = containers.get(dimension());
        if (stored == null) return;
        long[] positions = containerPositions(openPos, -1);
        for (int i = 0; i < positions.length; i++) {
            ItemStack[] arr = stored.get(positions[i]);
            if (arr == null) continue;
            int local = slot - i * 27;
            if (positions.length == 1) local = slot;
            if (local >= 0 && local < arr.length) {
                arr[local] = item;
                markDirty(blockX(positions[i]) >> 4, blockZ(positions[i]) >> 4);
            }
        }
    }

    private void store(ItemStack[] slots) {
        String dim = dimension();
        int x = blockX(openPos);
        int y = blockY(openPos);
        int z = blockZ(openPos);
        Chunk chunk = CACHE.getChunkCache().get(x >> 4, z >> 4);
        if (chunk == null) return;
        String block = data.blockName(chunk.getBlockStateId(x & 15, y, z & 15));
        if (block.equals("minecraft:ender_chest")) {
            openEnder = true;
            enderItems = slots;
            enderDirty = true;
            flushEnder();
            return;
        }
        if (!hasBlockEntity(chunk, x, y, z)) return;
        Long2ObjectOpenHashMap<ItemStack[]> stored = containers.computeIfAbsent(dim, k -> new Long2ObjectOpenHashMap<>());
        long[] positions = containerPositions(openPos, slots.length);
        if (positions.length == 2) {
            ItemStack[] first = new ItemStack[27];
            ItemStack[] second = new ItemStack[27];
            System.arraycopy(slots, 0, first, 0, 27);
            System.arraycopy(slots, 27, second, 0, 27);
            stored.put(positions[0], first);
            stored.put(positions[1], second);
            markDirty(blockX(positions[1]) >> 4, blockZ(positions[1]) >> 4);
        } else {
            stored.put(openPos, slots);
        }
        markDirty(x >> 4, z >> 4);
        containersCaptured.incrementAndGet();
    }

    private long[] containerPositions(long pos, int size) {
        int x = blockX(pos);
        int y = blockY(pos);
        int z = blockZ(pos);
        Chunk chunk = CACHE.getChunkCache().get(x >> 4, z >> 4);
        if (chunk == null) return new long[]{pos};
        int state = chunk.getBlockStateId(x & 15, y, z & 15);
        String name = data.blockName(state);
        if (!name.equals("minecraft:chest") && !name.equals("minecraft:trapped_chest")) return new long[]{pos};
        if (size >= 0 && size != 54) return new long[]{pos};
        String type = data.stateProperty(state, "type");
        String facing = data.stateProperty(state, "facing");
        if (type == null || facing == null || type.equals("single")) return new long[]{pos};
        int[] dir = switch (facing) {
            case "north" -> new int[]{1, 0};
            case "south" -> new int[]{-1, 0};
            case "west" -> new int[]{0, -1};
            default -> new int[]{0, 1};
        };
        if (type.equals("right")) {
            long other = ChunkEncoder.blockKey(x - dir[0], y, z - dir[1]);
            return new long[]{pos, other};
        }
        long other = ChunkEncoder.blockKey(x + dir[0], y, z + dir[1]);
        return new long[]{other, pos};
    }

    private static boolean hasBlockEntity(Chunk chunk, int x, int y, int z) {
        synchronized (chunk.getBlockEntities()) {
            for (BlockEntityInfo b : chunk.getBlockEntities()) {
                if ((b.getX() & 15) == (x & 15) && b.getY() == y && (b.getZ() & 15) == (z & 15)) return true;
            }
        }
        return false;
    }

    static int blockX(long key) {
        return (int) (key >> 38);
    }

    static int blockY(long key) {
        return (int) (key << 52 >> 52);
    }

    static int blockZ(long key) {
        return (int) (key << 26 >> 38);
    }

    public int dirtyCount() {
        return dirty.size();
    }
}
