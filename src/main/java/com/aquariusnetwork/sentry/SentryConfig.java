package com.aquariusnetwork.sentry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Plugin configuration, saved at plugins/config/aquarius-sentry.json. Public mutable fields.
 */
public class SentryConfig {

    /** Master switch. Off by default now that Sentry ships inside AquariusProxy. */
    public boolean enabled = false;

    /** How far (eye to block centre) a player can be and still be blamed for a block change. */
    public double reach = 6.0;

    /** Log what the bot itself (or whoever controls it) does. */
    public boolean logSelf = false;

    /** Log block changes that nobody nearby can be blamed for, outside zones. Inside zones they are always logged. */
    public boolean logUnattributedOutsideZones = false;

    /** Per-category logging switches (missing = category default). */
    public Map<String, Boolean> log = new LinkedHashMap<>();

    /** Players whose actions are logged but never alerted (friends, alts). Lower-case names. */
    public List<String> ignorePlayers = new ArrayList<>();

    /** Log every tab-list join and leave (very busy on 2b2t). */
    public boolean tablistJoinLeave = false;

    /** Death messages from chat: off, nearby (victim or killer in range), all. */
    public String deathMessages = "nearby";

    /** Save map art seen in item frames as PNG files. */
    public boolean saveMaps = true;

    /** Sound names (or name endings) worth logging, from ClientboundSound / SoundEntity packets. */
    public List<String> sounds = new ArrayList<>(List.of(
        "block.enchantment_table.use",
        "block.beacon.activate",
        "block.beacon.deactivate",
        "block.beacon.power_select",
        "block.respawn_anchor.charge",
        "block.respawn_anchor.set_spawn",
        "block.respawn_anchor.deplete",
        "block.conduit.activate",
        "block.end_portal.spawn",
        "item.armor.equip_elytra",
        "item.lodestone_compass.lock",
        "ui.loom.take_result",
        "ui.cartography_table.take_result",
        "ui.stonecutter.take_result",
        "entity.player.levelup",
        "entity.lightning_bolt.thunder",
        "entity.wither.spawn",
        "block.vault.open_shutter"
    ));

    /** Entity types (lower-case) whose appearance and removal are logged under ENTITIES. */
    public List<String> notableEntities = new ArrayList<>(List.of(
        "end_crystal", "item_frame", "glow_item_frame", "armor_stand", "painting",
        "minecart", "chest_minecart", "hopper_minecart", "furnace_minecart", "tnt_minecart",
        "oak_boat", "spruce_boat", "birch_boat", "jungle_boat", "acacia_boat", "dark_oak_boat", "mangrove_boat",
        "cherry_boat", "pale_oak_boat", "bamboo_raft",
        "oak_chest_boat", "spruce_chest_boat", "birch_chest_boat", "jungle_chest_boat", "acacia_chest_boat",
        "dark_oak_chest_boat", "mangrove_chest_boat", "cherry_chest_boat", "pale_oak_chest_boat", "bamboo_chest_raft",
        "donkey", "mule", "llama", "trader_llama", "tnt", "wither", "ender_dragon", "lightning_bolt"
    ));

    public Alerts alerts = new Alerts();

    public List<Zone> zones = new ArrayList<>();

    public static class Alerts {
        public boolean enabled = true;
        /** Only alert on events inside a zone (except categories with no location, like world events). */
        public boolean zonesOnly = true;
        /** Alerts are batched and sent at most this often. */
        public int intervalSeconds = 15;
        /** Send alerts through the proxy's own Discord bot (when it is running). */
        public boolean proxyDiscord = true;
        /** Discord channel id for sentry alerts (the proxy's bot must be able to post there). Empty = the proxy's main channel. */
        public String channelId = "";
        /** Optional Discord webhook URL; alerts go there too when set. */
        public String webhookUrl = "";
        /** Minimum confidence for a player-blamed event to alert: CONFIRMED, HIGH, MEDIUM, LOW, UNKNOWN. */
        public String minConfidence = "LOW";
        /** Per-category alert switches (missing = category default). */
        public Map<String, Boolean> categories = new LinkedHashMap<>();
    }

    public static class Zone {
        public String name = "base";
        /** overworld, the_nether or the_end */
        public String dimension = "overworld";
        public int minX, minZ, maxX, maxZ;
        public int minY = -64;
        public int maxY = 320;
        public boolean alerts = true;
        /** Keep block snapshots of this zone and report what changed while the bot was away. */
        public boolean awayDiff = true;

        public boolean contains(String dim, double x, double y, double z) {
            return dimension.equalsIgnoreCase(dim)
                && x >= minX && x < maxX + 1 && z >= minZ && z < maxZ + 1 && y >= minY && y < maxY + 1;
        }

        public boolean intersectsChunk(String dim, int cx, int cz) {
            if (!dimension.equalsIgnoreCase(dim)) return false;
            int x0 = cx << 4, z0 = cz << 4;
            return x0 <= maxX && x0 + 15 >= minX && z0 <= maxZ && z0 + 15 >= minZ;
        }

        public String describe() {
            return name + " (" + dimension + " " + minX + "," + minZ + " to " + maxX + "," + maxZ
                + ", y " + minY + ".." + maxY + (alerts ? "" : ", no alerts") + (awayDiff ? "" : ", no away-diff") + ")";
        }
    }

    public boolean logs(Category c) {
        return log.getOrDefault(c.name(), c.defaultLog);
    }

    public boolean alerts(Category c) {
        return alerts.categories.getOrDefault(c.name(), c.defaultAlert);
    }

    public boolean ignored(String player) {
        return player != null && ignorePlayers.contains(player.toLowerCase(Locale.ROOT));
    }

    /** Fill in missing keys so the saved file shows every option. */
    public void normalize() {
        if (log == null) log = new LinkedHashMap<>();
        if (alerts == null) alerts = new Alerts();
        if (alerts.categories == null) alerts.categories = new LinkedHashMap<>();
        if (alerts.channelId == null) alerts.channelId = "";
        for (Category c : Category.values()) {
            log.putIfAbsent(c.name(), c.defaultLog);
            alerts.categories.putIfAbsent(c.name(), c.defaultAlert);
        }
        if (zones == null) zones = new ArrayList<>();
        if (ignorePlayers == null) ignorePlayers = new ArrayList<>();
        ignorePlayers.replaceAll(s -> s.toLowerCase(Locale.ROOT));
        if (sounds == null) sounds = new ArrayList<>();
        if (notableEntities == null) notableEntities = new ArrayList<>();
        if (reach < 1) reach = 6.0;
        if (alerts.intervalSeconds < 5) alerts.intervalSeconds = 5;
    }
}
