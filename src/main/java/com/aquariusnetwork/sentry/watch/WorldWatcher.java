package com.aquariusnetwork.sentry.watch;

import ar.com.hjg.pngj.ImageInfo;
import ar.com.hjg.pngj.ImageLineHelper;
import ar.com.hjg.pngj.ImageLineInt;
import ar.com.hjg.pngj.PngWriter;
import com.aquarius.event.chat.DeathMessageChatEvent;
import com.aquarius.feature.deathmessages.DeathMessageParseResult;
import com.aquarius.feature.map.MapRenderer;
import com.aquariusnetwork.sentry.Category;
import com.aquariusnetwork.sentry.core.Attribution;
import com.aquariusnetwork.sentry.core.Confidence;
import com.aquariusnetwork.sentry.core.Hub;
import com.aquariusnetwork.sentry.core.Names;
import com.aquariusnetwork.sentry.core.SentryEvent;
import com.aquariusnetwork.sentry.track.Attributor;
import com.aquariusnetwork.sentry.track.Cand;
import com.aquariusnetwork.sentry.track.Tracker;
import org.geysermc.mcprotocollib.protocol.data.game.PlayerListEntry;
import org.geysermc.mcprotocollib.protocol.data.game.PlayerListEntryAction;
import org.geysermc.mcprotocollib.protocol.data.game.level.map.MapData;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundPlayerInfoRemovePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundPlayerInfoUpdatePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundMapItemDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundSoundPacket;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.aquarius.Globals.CACHE;

/** Located sounds, tab list changes, map art and death messages. */
public final class WorldWatcher {
    private final Hub hub;
    private EntityWatcher entities;

    /** map id -> 128x128 colour indices, merged from partial updates (worker thread) */
    private final Map<Integer, byte[]> maps = new HashMap<>();
    private final Set<Integer> dirtyMaps = new HashSet<>();
    private final Set<Integer> announcedMaps = new HashSet<>();
    /** map id -> where we saw it in a frame "dim x y z" */
    private final Map<Integer, String> mapFrames = new ConcurrentHashMap<>();

    public WorldWatcher(Hub hub) {
        this.hub = hub;
    }

    public void setEntities(EntityWatcher entities) {
        this.entities = entities;
    }

    public boolean interestingSound(String name) {
        for (String s : hub.cfg().sounds) if (name.equals(s) || name.endsWith(s)) return true;
        return false;
    }

    // ---------------------------------------------------------------- network thread

    public void onSound(ClientboundSoundPacket p) {
        String sound = p.getSound() == null ? null : p.getSound().getName();
        if (sound == null || !interestingSound(sound)) return;
        double x = p.getX(), y = p.getY(), z = p.getZ();
        if (!hub.rateLimit("sound|" + sound + "|" + (int) x + "|" + (int) y + "|" + (int) z, 3000)) return;
        long now = System.currentTimeMillis();
        String dim = Names.dimension();
        List<Cand> cands = Tracker.near(x, y, z, 10);
        hub.later(150, () -> {
            Attribution a = Attributor.blame(hub.tracker, cands, x, y, z, now, 8, 3000, 300);
            SentryEvent e = SentryEvent.of(Category.SOUNDS, "sound", now).at(dim, x, y, z).put("sound", sound).put("noAlert", true);
            if (a.known()) e.by(a);
            hub.emit(e.msg(sound + (a.known() ? " near " + a.name() : "")));
        });
    }

    public void onPlayerInfoUpdate(ClientboundPlayerInfoUpdatePacket p) {
        boolean add = p.getActions().contains(PlayerListEntryAction.ADD_PLAYER);
        boolean gm = p.getActions().contains(PlayerListEntryAction.UPDATE_GAME_MODE);
        long now = System.currentTimeMillis();
        for (PlayerListEntry e : p.getEntries()) {
            UUID u = e.getProfileId();
            if (add) {
                if (!hub.cfg().tablistJoinLeave) continue;
                String name = e.getName() != null ? e.getName() : e.getProfile() != null ? e.getProfile().getName() : String.valueOf(u);
                hub.run(() -> hub.emit(SentryEvent.of(Category.PLAYERS, "join", now)
                    .player(name, u, Confidence.CONFIRMED, "tab list").put("noAlert", true).msg(name + " joined the server")));
            } else if (gm && e.getGameMode() != null) {
                String before = Names.gameMode(u);
                String after = e.getGameMode().name().toLowerCase(Locale.ROOT);
                if (before == null || before.equals(after)) continue;
                String name = Names.playerNameOrUuid(u);
                hub.run(() -> hub.emit(SentryEvent.of(Category.PLAYERS, "gamemode", now)
                    .player(name, u, Confidence.CONFIRMED, "tab list").put("before", before).put("after", after)
                    .msg(name + " changed gamemode from " + before + " to " + after)));
            }
        }
    }

    public void onPlayerInfoRemove(ClientboundPlayerInfoRemovePacket p) {
        if (!hub.cfg().tablistJoinLeave) return;
        long now = System.currentTimeMillis();
        for (UUID u : p.getProfileIds()) {
            String name = Names.playerNameOrUuid(u);
            hub.run(() -> hub.emit(SentryEvent.of(Category.PLAYERS, "leave", now)
                .player(name, u, Confidence.CONFIRMED, "tab list").put("noAlert", true).msg(name + " left the server")));
        }
    }

    public void onMapData(ClientboundMapItemDataPacket p) {
        MapData d = p.getData();
        if (d == null || d.getData() == null) return;
        int id = p.getMapId();
        int cols = d.getColumns(), rows = d.getRows(), ox = d.getX(), oy = d.getY();
        byte[] data = d.getData().clone();
        boolean locked = p.isLocked();
        hub.run(() -> {
            byte[] img = maps.computeIfAbsent(id, k -> new byte[128 * 128]);
            for (int r = 0; r < rows; r++)
                for (int c = 0; c < cols; c++) {
                    int px = ox + c, py = oy + r, i = c + r * cols;
                    if (px < 128 && py < 128 && i < data.length) img[px + py * 128] = data[i];
                }
            dirtyMaps.add(id);
            if (announcedMaps.add(id)) {
                String where = mapFrames.get(id);
                SentryEvent e = SentryEvent.of(Category.MAPS, "map_seen").put("map_id", id).put("locked", locked)
                    .put("in_frame_at", where).put("noAlert", true)
                    .msg("map #" + id + (where != null ? " in an item frame" : "") + (hub.cfg().saveMaps ? " (saved as maps/map_" + id + ".png)" : ""));
                if (where != null) {
                    String[] s = where.split(" ");
                    e.at(s[0], Double.parseDouble(s[1]), Double.parseDouble(s[2]), Double.parseDouble(s[3]));
                }
                hub.emit(e);
            }
        });
    }

    /** Network thread: remember where a map is framed so the map event can say where it is. */
    public void mapInFrame(int mapId, double x, double y, double z, String dim) {
        if (mapId >= 0) mapFrames.put(mapId, dim + " " + Math.floor(x) + " " + Math.floor(y) + " " + Math.floor(z));
    }

    // ---------------------------------------------------------------- events / worker

    public void onDeathMessage(DeathMessageChatEvent ev) {
        String mode = hub.cfg().deathMessages == null ? "nearby" : hub.cfg().deathMessages.toLowerCase(Locale.ROOT);
        if (mode.equals("off")) return;
        DeathMessageParseResult r = ev.deathMessage();
        if (r == null) return;
        String victim = r.victim();
        String killer = r.killer().map(k -> k.name()).orElse(null);
        String weapon = r.weapon().orElse(null);
        boolean near = entities != null && (entities.inView(victim) || killer != null && entities.inView(killer));
        if (mode.equals("nearby") && !near) return;
        long now = System.currentTimeMillis();
        String msg = ev.message();
        hub.run(() -> {
            SentryEvent e = SentryEvent.of(Category.PLAYERS, "death_message", now)
                .put("victim", victim).put("killer", killer).put("weapon", weapon).put("in_view", near)
                .put("noAlert", !near ? Boolean.TRUE : null).msg(msg);
            if (killer != null) e.player(killer, null, Confidence.CONFIRMED, "server death message");
            hub.emit(e);
        });
    }

    /** Worker thread, every 10 s: write changed maps as PNG. */
    public void saveMaps() {
        if (!hub.cfg().saveMaps || dirtyMaps.isEmpty()) return;
        Path dir = Hub.DATA_DIR.resolve("maps");
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            return;
        }
        for (Integer id : dirtyMaps) {
            byte[] img = maps.get(id);
            if (img == null) continue;
            try (OutputStream out = Files.newOutputStream(dir.resolve("map_" + id + ".png"))) {
                ImageInfo info = new ImageInfo(128, 128, 8, false);
                PngWriter png = new PngWriter(out, info);
                for (int row = 0; row < 128; row++) {
                    ImageLineInt line = new ImageLineInt(info);
                    for (int col = 0; col < 128; col++)
                        ImageLineHelper.setPixelRGB8(line, col, MapRenderer.getColorFromPackedId(img[col + row * 128]));
                    png.writeRow(line);
                }
                png.end();
            } catch (Throwable t) {
                hub.error(t);
            }
        }
        dirtyMaps.clear();
    }

    public int mapCount() {
        return maps.size();
    }

    static String nameOf(UUID u) {
        try {
            Optional<PlayerListEntry> e = CACHE.getTabListCache().get(u);
            return e.map(PlayerListEntry::getName).orElse(null);
        } catch (Throwable t) {
            return null;
        }
    }
}
