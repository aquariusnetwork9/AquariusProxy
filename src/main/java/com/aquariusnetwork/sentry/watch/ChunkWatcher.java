package com.aquariusnetwork.sentry.watch;

import com.aquarius.cache.data.chunk.Chunk;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockRegistry;
import com.aquarius.mc.dimension.DimensionData;
import com.aquariusnetwork.sentry.Category;
import com.aquariusnetwork.sentry.SentryConfig;
import com.aquariusnetwork.sentry.core.Attribution;
import com.aquariusnetwork.sentry.core.Hub;
import com.aquariusnetwork.sentry.core.Names;
import com.aquariusnetwork.sentry.core.SentryEvent;
import com.aquariusnetwork.sentry.track.Attributor;
import com.aquariusnetwork.sentry.track.Cand;
import com.aquariusnetwork.sentry.track.Tracker;
import com.viaversion.nbt.mini.MNBT;
import com.viaversion.nbt.tag.CompoundTag;
import org.geysermc.mcprotocollib.protocol.data.game.chunk.ChunkSection;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockEntityInfo;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockEntityType;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockEntityDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundLevelChunkWithLightPacket;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static com.aquarius.Globals.BLOCK_DATA;

/**
 * Per-chunk work: generation era (old/new), the liquid-flow new-chunk hint, portals, signs/heads/banners/
 * spawners, and zone snapshots for "what changed while the bot was away".
 */
public final class ChunkWatcher {
    private static final int SNAPSHOT_MAGIC = 0x41534E31; // "ASN1"

    private static final Set<String> OVERWORLD_NEW = Set.of(
        "copper_ore", "deepslate_copper_ore", "amethyst_block", "budding_amethyst", "calcite", "smooth_basalt",
        "dripstone_block", "pointed_dripstone", "moss_block", "moss_carpet", "azalea", "flowering_azalea", "cave_vines",
        "cave_vines_plant", "big_dripleaf", "big_dripleaf_stem", "small_dripleaf", "glow_lichen", "kelp", "kelp_plant",
        "seagrass", "tall_seagrass", "sea_pickle", "bamboo", "sweet_berry_bush", "bee_nest", "powder_snow", "mud",
        "mangrove_log", "mangrove_roots", "sculk", "sculk_vein", "cherry_log", "cherry_leaves", "pale_oak_log",
        "blue_ice", "raw_iron_block", "raw_copper_block", "suspicious_sand", "suspicious_gravel", "trial_spawner",
        "tube_coral_block", "brain_coral_block", "bubble_coral_block", "fire_coral_block", "horn_coral_block");
    private static final Set<String> NETHER_NEW = Set.of(
        "ancient_debris", "blackstone", "basalt", "crimson_nylium", "warped_nylium", "nether_gold_ore", "soul_soil",
        "crimson_stem", "warped_stem", "shroomlight", "twisting_vines", "twisting_vines_plant", "weeping_vines",
        "weeping_vines_plant", "nether_sprouts", "crimson_fungus", "warped_fungus", "crimson_roots", "warped_roots",
        "warped_wart_block", "gilded_blackstone");
    private static final Set<String> PORTALS = Set.of("nether_portal", "end_portal", "end_gateway", "end_portal_frame");

    private final Hub hub;
    public final Catalog catalog = new Catalog();

    // state id lookups, built on first use (worker thread)
    private boolean[] owNew, netherNew, flowing, portal;
    private int[] stateBlock;

    // worker thread only
    private final Map<String, Byte> chunkFlags = new HashMap<>();   // 1 = flowing liquid at load, 2 = hint reported
    private final Map<Long, String> knownSigns = new HashMap<>();   // pos -> sign text, for edit detection
    /** zone chunks currently loaded: "dim|cx|cz" (network + worker) */
    private final Set<String> loadedZoneChunks = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public ChunkWatcher(Hub hub) {
        this.hub = hub;
    }

    public void open() {
        hub.run(() -> catalog.open(Hub.serverKey()));
    }

    public void reset() {
        hub.run(() -> {
            chunkFlags.clear();
            knownSigns.clear();
        });
    }

    private void buildTables() {
        if (stateBlock != null) return;
        int n = BLOCK_DATA.blockStateRegistrySize() + 16;
        owNew = new boolean[n];
        netherNew = new boolean[n];
        flowing = new boolean[n];
        portal = new boolean[n];
        stateBlock = new int[n];
        for (Block b : BlockRegistry.REGISTRY.getIdMap().values()) {
            String name = b.name();
            boolean ow = OVERWORLD_NEW.contains(name), ne = NETHER_NEW.contains(name), po = PORTALS.contains(name);
            boolean fl = name.equals("water") || name.equals("lava");
            for (int s = b.minStateId(); s <= b.maxStateId() && s < n; s++) {
                stateBlock[s] = b.id();
                owNew[s] = ow;
                netherNew[s] = ne;
                portal[s] = po;
                flowing[s] = fl && s != b.minStateId();
            }
        }
    }

    // ---------------------------------------------------------------- network thread

    public void onChunk(ClientboundLevelChunkWithLightPacket p) {
        String dim = Names.dimension();
        int minY;
        try {
            DimensionData d = World.getCurrentDimension();
            minY = d == null ? -64 : d.minY();
        } catch (Throwable t) {
            minY = -64;
        }
        int cx = p.getX(), cz = p.getZ();
        ChunkSection[] sections = p.getSections();
        BlockEntityInfo[] bes = p.getBlockEntities();
        int fMinY = minY;
        boolean zone = !zonesFor(dim, cx, cz).isEmpty();
        if (zone) loadedZoneChunks.add(dim + "|" + cx + "|" + cz);
        hub.run(() -> processChunk(dim, cx, cz, fMinY, sections, bes, zone));
    }

    public void onForget(int cx, int cz) {
        String dim = Names.dimension();
        String key = dim + "|" + cx + "|" + cz;
        if (!loadedZoneChunks.remove(key)) return;
        Snapshot s = snapshotFromCache(cx, cz);
        if (s != null) hub.run(() -> writeSnapshot(dim, cx, cz, s));
    }

    public void onBlockEntity(ClientboundBlockEntityDataPacket p) {
        BlockEntityType type = p.getType();
        if (type != BlockEntityType.SIGN && type != BlockEntityType.HANGING_SIGN && type != BlockEntityType.SKULL
            && type != BlockEntityType.BANNER && type != BlockEntityType.MOB_SPAWNER) return;
        int x = p.getX(), y = p.getY(), z = p.getZ();
        MNBT nbt = p.getNbt();
        String dim = Names.dimension();
        long now = System.currentTimeMillis();
        List<Cand> cands = Tracker.near(x + 0.5, y + 0.5, z + 0.5, hub.cfg().reach + 2);
        hub.later(150, () -> blockEntity(dim, type, x, y, z, nbt, true, cands, now));
    }

    // ---------------------------------------------------------------- worker thread

    record Snapshot(int minY, int height, char[] states) {}

    void processChunk(String dim, int cx, int cz, int minY, ChunkSection[] sections, BlockEntityInfo[] bes, boolean zone) {
        buildTables();
        boolean overworld = dim.equals("overworld"), nether = dim.equals("the_nether");
        boolean newGen = false, hasFlow = false;
        String eraMarker = null;
        Map<String, int[]> portals = new LinkedHashMap<>();
        if (sections != null) {
            for (int si = 0; si < sections.length; si++) {
                ChunkSection sec = sections[si];
                if (sec == null || sec.isBlockCountEmpty()) continue;
                int baseY = minY + si * 16;
                boolean eraCheck = overworld ? baseY >= 0 : nether;
                for (int y = 0; y < 16; y++)
                    for (int z = 0; z < 16; z++)
                        for (int x = 0; x < 16; x++) {
                            int s = sec.getBlock(x, y, z);
                            if (s <= 0 || s >= stateBlock.length) continue;
                            if (flowing[s]) hasFlow = true;
                            if (portal[s]) {
                                String n = Names.blockName(s);
                                portals.putIfAbsent(n, new int[]{(cx << 4) + x, baseY + y, (cz << 4) + z});
                            }
                            if (eraCheck && !newGen && (overworld ? owNew[s] : netherNew[s])) {
                                newGen = true;
                                eraMarker = Names.blockName(s);
                            }
                        }
            }
        }
        String ck = dim + "|" + cx + "|" + cz;
        chunkFlags.put(ck, (byte) (hasFlow ? 1 : 0));
        if (chunkFlags.size() > 200_000) chunkFlags.clear();

        if ((overworld || nether) && catalog.add("era|" + Hub.serverKey() + "|" + ck)) {
            String era = overworld ? (newGen ? "new (generated 1.13 or later)" : "old (no 1.13+ blocks found above y 0)")
                : (newGen ? "new (generated 1.16 or later)" : "old (no 1.16+ blocks found)");
            hub.emit(SentryEvent.of(Category.CHUNKS, "chunk_era").at(dim, (cx << 4) + 8, 64, (cz << 4) + 8)
                .put("chunk_x", cx).put("chunk_z", cz).put("era", newGen ? "new" : "old").put("marker", eraMarker)
                .put("noAlert", true).msg("chunk " + cx + "," + cz + ": " + era));
        }
        for (Map.Entry<String, int[]> pe : portals.entrySet()) {
            int[] at = pe.getValue();
            if (!catalog.add("portal|" + dim + "|" + cx + "|" + cz + "|" + pe.getKey())) continue;
            hub.emit(SentryEvent.of(Category.DISCOVERIES, "portal").at(dim, at[0], at[1], at[2]).put("block", pe.getKey())
                .put("noAlert", true).msg(pe.getKey().replace('_', ' ') + " found"));
        }
        if (bes != null) {
            for (BlockEntityInfo be : bes) {
                int x = be.getX(), z = be.getZ();
                if (x >= 0 && x < 16 && z >= 0 && z < 16) {
                    x += cx << 4;
                    z += cz << 4;
                }
                blockEntity(dim, be.getType(), x, be.getY(), z, be.getNbt(), false, List.of(), System.currentTimeMillis());
            }
        }
        if (zone && sections != null) awayDiff(dim, cx, cz, new Snapshot(minY, sections.length * 16, statesOf(sections)));
    }

    /** A flowing-liquid update arrived (worker thread). */
    public void liveFlow(String dim, int cx, int cz) {
        String ck = dim + "|" + cx + "|" + cz;
        Byte f = chunkFlags.get(ck);
        if (f == null || (f & 3) != 0) return;
        chunkFlags.put(ck, (byte) (f | 2));
        hub.emit(SentryEvent.of(Category.CHUNKS, "new_chunk_hint").at(dim, (cx << 4) + 8, 64, (cz << 4) + 8)
            .put("chunk_x", cx).put("chunk_z", cz).put("noAlert", true)
            .msg("liquid started flowing in chunk " + cx + "," + cz + ", which had no flowing liquid when it loaded: "
                + "it was probably generated just now (nobody had loaded it before)"));
    }

    private void blockEntity(String dim, BlockEntityType type, int x, int y, int z, MNBT nbt, boolean live, List<Cand> cands, long time) {
        if (type == null) return;
        CompoundTag tag = Nbt.read(nbt);
        if (tag == null) return;
        long pos = Tracker.pack(x, y, z);
        switch (type) {
            case SIGN, HANGING_SIGN -> {
                String text = Nbt.signText(tag);
                String before = knownSigns.put(pos, text == null ? "" : text);
                if (knownSigns.size() > 100_000) knownSigns.clear();
                if (text == null) return;
                if (live && before != null && !before.equals(text)) {
                    Attribution a = Attributor.blame(hub.tracker, cands, x + 0.5, y + 0.5, z + 0.5, time, hub.cfg().reach, 10_000, 500);
                    hub.emit(SentryEvent.of(Category.INTERACTIONS, "sign_edit", time).at(dim, x, y, z).by(a)
                        .put("text", text).put("before", before).msg(a.who() + " wrote on a sign: \"" + text + "\""));
                    catalog.add("sign|" + dim + "|" + x + "|" + y + "|" + z + "|" + text.hashCode());
                    return;
                }
                if (!catalog.add("sign|" + dim + "|" + x + "|" + y + "|" + z + "|" + text.hashCode())) return;
                SentryEvent e = SentryEvent.of(Category.DISCOVERIES, "sign", time).at(dim, x, y, z).put("text", text);
                if (live) {
                    Attribution a = Attributor.blame(hub.tracker, cands, x + 0.5, y + 0.5, z + 0.5, time, hub.cfg().reach, 10_000, 500);
                    e.by(a).msg(a.who() + " wrote on a new sign: \"" + text + "\"");
                } else {
                    e.put("noAlert", true).msg("sign: \"" + text + "\"");
                }
                hub.emit(e);
            }
            case SKULL -> {
                CompoundTag profile = Nbt.compound(tag, "profile");
                String owner = profile != null ? Nbt.string(profile, "name") : Nbt.string(tag, "profile");
                if (owner == null || owner.isEmpty()) return;
                if (!catalog.add("head|" + dim + "|" + x + "|" + y + "|" + z + "|" + owner)) return;
                SentryEvent e = SentryEvent.of(Category.DISCOVERIES, "player_head", time).at(dim, x, y, z).put("owner", owner);
                if (live) {
                    Attribution a = Attributor.blame(hub.tracker, cands, x + 0.5, y + 0.5, z + 0.5, time, hub.cfg().reach, 1500, 300);
                    e.by(a).msg(a.who() + " placed the head of " + owner);
                } else {
                    e.put("noAlert", true).msg("player head of " + owner);
                }
                hub.emit(e);
            }
            case BANNER -> {
                String name = Nbt.text(Nbt.get(tag, "CustomName"));
                int patterns = Nbt.list(tag, "patterns").size();
                if (name.isEmpty() && patterns == 0) return;
                if (!catalog.add("banner|" + dim + "|" + x + "|" + y + "|" + z + "|" + name + "|" + patterns)) return;
                hub.emit(SentryEvent.of(Category.DISCOVERIES, "banner", time).at(dim, x, y, z).put("name", name.isEmpty() ? null : name)
                    .put("patterns", patterns).put("noAlert", true)
                    .msg("banner" + (name.isEmpty() ? "" : " named \"" + name + "\"") + " with " + patterns + " pattern layers"));
            }
            case MOB_SPAWNER -> {
                CompoundTag spawn = Nbt.compound(tag, "SpawnData");
                CompoundTag ent = spawn == null ? null : Nbt.compound(spawn, "entity");
                String mob = ent == null ? null : Nbt.string(ent, "id");
                if (mob == null) mob = "unknown";
                if (mob.startsWith("minecraft:")) mob = mob.substring(10);
                if (!catalog.add("spawner|" + dim + "|" + x + "|" + y + "|" + z)) return;
                hub.emit(SentryEvent.of(Category.DISCOVERIES, "spawner", time).at(dim, x, y, z).put("mob", mob)
                    .put("noAlert", true).msg(mob + " spawner"));
            }
            default -> {
            }
        }
    }

    // ---------------------------------------------------------------- zone snapshots

    private List<SentryConfig.Zone> zonesFor(String dim, int cx, int cz) {
        List<SentryConfig.Zone> out = new ArrayList<>(1);
        for (SentryConfig.Zone z : hub.cfg().zones) if (z.awayDiff && z.intersectsChunk(dim, cx, cz)) out.add(z);
        return out;
    }

    private static char[] statesOf(ChunkSection[] sections) {
        char[] out = new char[sections.length * 16 * 256];
        for (int si = 0; si < sections.length; si++) {
            ChunkSection s = sections[si];
            if (s == null) continue;
            int base = si * 16 * 256;
            for (int y = 0; y < 16; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++)
                        out[base + (y * 16 + z) * 16 + x] = (char) s.getBlock(x, y, z);
        }
        return out;
    }

    private Snapshot snapshotFromCache(int cx, int cz) {
        try {
            Chunk c = World.getChunk(cx, cz);
            if (c == null) return null;
            ChunkSection[] secs = c.getSections();
            return new Snapshot(c.minY(), secs.length * 16, statesOf(secs));
        } catch (Throwable t) {
            return null;
        }
    }

    /** Save the zone chunks that are loaded now (every few minutes, and on dimension change or disconnect). Any thread. */
    public void flushSnapshots() {
        for (String key : new ArrayList<>(loadedZoneChunks)) {
            String[] k = key.split("\\|");
            if (!k[0].equals(Names.dimension())) {
                loadedZoneChunks.remove(key);
                continue;
            }
            int cx = Integer.parseInt(k[1]), cz = Integer.parseInt(k[2]);
            Snapshot s = snapshotFromCache(cx, cz);
            if (s != null) hub.run(() -> writeSnapshot(k[0], cx, cz, s));
        }
    }

    public int loadedZoneChunks() {
        return loadedZoneChunks.size();
    }

    private Path snapshotFile(String dim, int cx, int cz) {
        return Hub.DATA_DIR.resolve("snapshots").resolve(Hub.serverKey()).resolve(dim).resolve(cx + "_" + cz + ".bin.gz");
    }

    private void writeSnapshot(String dim, int cx, int cz, Snapshot s) {
        Path f = snapshotFile(dim, cx, cz);
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            try (OutputStream os = Files.newOutputStream(tmp);
                 DataOutputStream out = new DataOutputStream(new GZIPOutputStream(os, 1 << 16))) {
                out.writeInt(SNAPSHOT_MAGIC);
                out.writeInt(s.minY());
                out.writeInt(s.height());
                out.writeLong(System.currentTimeMillis());
                ByteBuffer buf = ByteBuffer.allocate(s.states().length * 2);
                buf.asCharBuffer().put(s.states());
                out.write(buf.array());
            }
            Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            hub.error(e);
        }
    }

    private record Stored(int minY, int height, long savedAt, char[] states) {}

    private Stored readSnapshot(Path f) {
        try (InputStream is = Files.newInputStream(f); DataInputStream in = new DataInputStream(new GZIPInputStream(is, 1 << 16))) {
            if (in.readInt() != SNAPSHOT_MAGIC) return null;
            int minY = in.readInt(), height = in.readInt();
            long saved = in.readLong();
            byte[] raw = in.readAllBytes();
            char[] states = new char[raw.length / 2];
            ByteBuffer.wrap(raw).asCharBuffer().get(states);
            return new Stored(minY, height, saved, states);
        } catch (Exception e) {
            return null;
        }
    }

    private void awayDiff(String dim, int cx, int cz, Snapshot now) {
        Path f = snapshotFile(dim, cx, cz);
        Stored old = Files.exists(f) ? readSnapshot(f) : null;
        if (old != null && old.minY() == now.minY() && old.height() == now.height() && old.states().length == now.states().length) {
            List<SentryConfig.Zone> zones = zonesFor(dim, cx, cz);
            Map<String, Integer> broken = new LinkedHashMap<>(), placed = new LinkedHashMap<>(), changed = new LinkedHashMap<>();
            List<String> spots = new ArrayList<>();
            Set<String> zoneNames = new HashSet<>();
            int total = 0;
            int[] first = null;
            char[] a = old.states(), b = now.states();
            for (int i = 0; i < a.length; i++) {
                if (a[i] == b[i]) continue;
                int sa = a[i], sb = b[i];
                if (sa < stateBlock.length && sb < stateBlock.length && stateBlock[sa] == stateBlock[sb]) continue; // same block, other state
                int x = (cx << 4) + (i & 15), z = (cz << 4) + ((i >> 4) & 15), y = now.minY() + (i >> 8);
                SentryConfig.Zone zone = null;
                for (SentryConfig.Zone zn : zones) if (zn.contains(dim, x, y, z)) zone = zn;
                if (zone == null) continue;
                String on = Names.blockName(sa), nn = Names.blockName(sb);
                if (BlockRules.noise(on) || BlockRules.noise(nn)) continue;
                boolean br = Names.isAir(nn) || BlockRules.fluid(nn);
                boolean pl = Names.isAir(on) || BlockRules.fluid(on);
                if ((BlockRules.maybeNatural(on) || BlockRules.maybeNatural(nn)) && !br) continue;
                if (br && BlockRules.falling(on)) continue;
                total++;
                zoneNames.add(zone.name);
                if (first == null) first = new int[]{x, y, z};
                if (br) broken.merge(on, 1, Integer::sum);
                else if (pl) placed.merge(nn, 1, Integer::sum);
                else changed.merge(on + "→" + nn, 1, Integer::sum);
                if (spots.size() < 200) spots.add(x + " " + y + " " + z + ": " + on + " → " + nn);
            }
            if (total > 0) {
                StringBuilder msg = new StringBuilder();
                msg.append(String.join(", ", zoneNames)).append(": ").append(total).append(total == 1 ? " block" : " blocks")
                    .append(" changed while the bot was away (chunk ").append(cx).append(',').append(cz).append(")");
                if (!broken.isEmpty()) msg.append("; broken: ").append(top(broken));
                if (!placed.isEmpty()) msg.append("; placed: ").append(top(placed));
                if (!changed.isEmpty()) msg.append("; changed: ").append(top(changed));
                hub.emit(SentryEvent.of(Category.AWAY, "changed_while_away").at(dim, first[0], first[1], first[2])
                    .put("chunk_x", cx).put("chunk_z", cz).put("since", Instant.ofEpochMilli(old.savedAt()).toString())
                    .put("broken", broken).put("placed", placed).put("changed", changed).put("spots", spots)
                    .msg(msg.toString()));
            }
        } else if (old == null) {
            hub.emit(SentryEvent.of(Category.AWAY, "baseline").at(dim, (cx << 4) + 8, 64, (cz << 4) + 8).put("noAlert", true)
                .put("chunk_x", cx).put("chunk_z", cz)
                .msg("first snapshot of zone chunk " + cx + "," + cz + " saved; changes from now on will be reported"));
        }
        writeSnapshot(dim, cx, cz, now);
    }

    private static String top(Map<String, Integer> m) {
        List<Map.Entry<String, Integer>> l = new ArrayList<>(m.entrySet());
        l.sort((x, y) -> y.getValue() - x.getValue());
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < l.size() && i < 5; i++) parts.add(l.get(i).getValue() + " " + l.get(i).getKey());
        if (l.size() > 5) parts.add("+" + (l.size() - 5) + " more kinds");
        return String.join(", ", parts);
    }
}
