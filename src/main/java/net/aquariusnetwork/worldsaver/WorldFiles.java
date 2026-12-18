package net.aquariusnetwork.worldsaver;

import com.viaversion.nbt.io.NBTIO;
import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.IntArrayTag;
import com.viaversion.nbt.tag.ListTag;
import com.viaversion.nbt.tag.StringTag;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

public final class WorldFiles {
    private static final String[] DIMENSIONS = {"minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"};

    private WorldFiles() {
    }

    public static Path regionDir(Path world, String dimension, GameData data) {
        String ns = "minecraft";
        String path = dimension;
        int colon = dimension.indexOf(':');
        if (colon >= 0) {
            ns = dimension.substring(0, colon);
            path = dimension.substring(colon + 1);
        }
        if (!data.modern && ns.equals("minecraft")) {
            switch (path) {
                case "overworld": return world.resolve("region");
                case "the_nether": return world.resolve("DIM-1").resolve("region");
                case "the_end": return world.resolve("DIM1").resolve("region");
                default: break;
            }
        }
        return world.resolve("dimensions").resolve(ns).resolve(path).resolve("region");
    }

    public static void ensure(Path world, String levelName, GameData data, int[] spawn, String spawnDimension, boolean safeRules) throws IOException {
        Files.createDirectories(world);
        if (Files.exists(world.resolve("level.dat"))) return;
        if (data.modern) {
            writeModern(world, levelName, data, spawn, spawnDimension, safeRules);
        } else {
            writeLegacy(world, levelName, data, spawn, safeRules);
        }
    }

    private static CompoundTag version(GameData data) {
        CompoundTag v = new CompoundTag();
        v.putInt("Id", data.dataVersion);
        v.putString("Name", data.versionName);
        v.putString("Series", "main");
        v.putByte("Snapshot", (byte) 0);
        return v;
    }

    private static CompoundTag dataPacks() {
        CompoundTag packs = new CompoundTag();
        ListTag<StringTag> enabled = new ListTag<>(StringTag.class);
        enabled.add(new StringTag("vanilla"));
        packs.put("Enabled", enabled);
        packs.put("Disabled", new ListTag<>(StringTag.class));
        return packs;
    }

    private static CompoundTag voidDimensions() {
        CompoundTag dims = new CompoundTag();
        for (String dim : DIMENSIONS) {
            CompoundTag settings = new CompoundTag();
            settings.put("layers", new ListTag<>(CompoundTag.class));
            settings.putString("biome", dim.equals("minecraft:the_nether") ? "minecraft:nether_wastes"
                : dim.equals("minecraft:the_end") ? "minecraft:the_end" : "minecraft:the_void");
            settings.putByte("features", (byte) 0);
            settings.putByte("lakes", (byte) 0);
            settings.put("structure_overrides", new ListTag<>(StringTag.class));
            CompoundTag generator = new CompoundTag();
            generator.putString("type", "minecraft:flat");
            generator.put("settings", settings);
            CompoundTag stem = new CompoundTag();
            stem.putString("type", dim);
            stem.put("generator", generator);
            dims.put(dim, stem);
        }
        return dims;
    }

    private static void writeLegacy(Path world, String levelName, GameData data, int[] spawn, boolean safeRules) throws IOException {
        CompoundTag d = new CompoundTag();
        d.putInt("DataVersion", data.dataVersion);
        d.putInt("version", 19133);
        d.put("Version", version(data));
        d.putString("LevelName", levelName);
        d.putInt("GameType", 1);
        d.putByte("allowCommands", (byte) 1);
        d.putByte("hardcore", (byte) 0);
        d.putByte("Difficulty", (byte) 0);
        d.putByte("initialized", (byte) 1);
        d.putByte("WasModded", (byte) 0);
        d.putLong("LastPlayed", System.currentTimeMillis());
        d.putLong("Time", 6000L);
        d.putLong("DayTime", 6000L);
        d.putInt("SpawnX", spawn[0]);
        d.putInt("SpawnY", spawn[1]);
        d.putInt("SpawnZ", spawn[2]);
        d.putFloat("SpawnAngle", 0f);
        d.put("DataPacks", dataPacks());
        CompoundTag gen = new CompoundTag();
        gen.putLong("seed", 0L);
        gen.putByte("generate_features", (byte) 0);
        gen.putByte("bonus_chest", (byte) 0);
        gen.put("dimensions", voidDimensions());
        d.put("WorldGenSettings", gen);
        CompoundTag dragon = new CompoundTag();
        dragon.putByte("DragonKilled", (byte) 1);
        dragon.putByte("PreviouslyKilled", (byte) 1);
        dragon.putByte("NeedsStateScanning", (byte) 0);
        d.put("DragonFight", dragon);
        if (safeRules) {
            CompoundTag rules = new CompoundTag();
            for (Map.Entry<String, String> e : Map.of(
                "keepInventory", "true",
                "doMobSpawning", "false",
                "doDaylightCycle", "false",
                "mobGriefing", "false",
                "doWeatherCycle", "false",
                "doFireTick", "false",
                "doVinesSpread", "false",
                "doTraderSpawning", "false",
                "doPatrolSpawning", "false",
                "doWardenSpawning", "false").entrySet()) {
                rules.putString(e.getKey(), e.getValue());
            }
            d.put("GameRules", rules);
        }
        CompoundTag root = new CompoundTag();
        root.put("Data", d);
        writeGzip(world.resolve("level.dat"), root);
    }

    private static void writeModern(Path world, String levelName, GameData data, int[] spawn, String spawnDimension, boolean safeRules) throws IOException {
        CompoundTag d = new CompoundTag();
        d.putInt("DataVersion", data.dataVersion);
        d.putInt("version", 19133);
        d.put("Version", version(data));
        d.putString("LevelName", levelName);
        d.putInt("GameType", 1);
        d.putByte("allowCommands", (byte) 1);
        d.putByte("initialized", (byte) 1);
        d.putByte("WasModded", (byte) 0);
        d.putLong("LastPlayed", System.currentTimeMillis());
        d.putLong("Time", 6000L);
        d.put("DataPacks", dataPacks());
        CompoundTag difficulty = new CompoundTag();
        difficulty.putString("difficulty", "peaceful");
        difficulty.putByte("hardcore", (byte) 0);
        difficulty.putByte("locked", (byte) 0);
        d.put("difficulty_settings", difficulty);
        CompoundTag spawnTag = new CompoundTag();
        spawnTag.put("pos", new IntArrayTag(spawn.clone()));
        spawnTag.putString("dimension", spawnDimension);
        spawnTag.putFloat("yaw", 0f);
        spawnTag.putFloat("pitch", 0f);
        d.put("spawn", spawnTag);
        CompoundTag root = new CompoundTag();
        root.put("Data", d);
        writeGzip(world.resolve("level.dat"), root);

        Path dataDir = world.resolve("data").resolve("minecraft");
        Files.createDirectories(dataDir);
        CompoundTag gen = new CompoundTag();
        gen.putLong("seed", 0L);
        gen.putByte("generate_structures", (byte) 0);
        gen.putByte("bonus_chest", (byte) 0);
        gen.put("dimensions", voidDimensions());
        writeGzip(dataDir.resolve("world_gen_settings.dat"), savedData(gen, data));

        Path endData = world.resolve("dimensions/minecraft/the_end/data/minecraft");
        Files.createDirectories(endData);
        CompoundTag dragon = new CompoundTag();
        dragon.putByte("dragon_killed", (byte) 1);
        dragon.putByte("previously_killed", (byte) 1);
        dragon.putByte("needs_state_scanning", (byte) 0);
        writeGzip(endData.resolve("ender_dragon_fight.dat"), savedData(dragon, data));

        if (safeRules) {
            CompoundTag rules = new CompoundTag();
            rules.putByte("minecraft:keep_inventory", (byte) 1);
            rules.putByte("minecraft:spawn_mobs", (byte) 0);
            rules.putByte("minecraft:spawn_monsters", (byte) 0);
            rules.putByte("minecraft:advance_time", (byte) 0);
            rules.putByte("minecraft:mob_griefing", (byte) 0);
            rules.putByte("minecraft:advance_weather", (byte) 0);
            rules.putInt("minecraft:fire_spread_radius_around_player", 0);
            rules.putByte("minecraft:spread_vines", (byte) 0);
            rules.putByte("minecraft:spawn_wandering_traders", (byte) 0);
            rules.putByte("minecraft:spawn_patrols", (byte) 0);
            rules.putByte("minecraft:spawn_wardens", (byte) 0);
            writeGzip(dataDir.resolve("game_rules.dat"), savedData(rules, data));
        }
    }

    private static CompoundTag savedData(CompoundTag payload, GameData data) {
        CompoundTag root = new CompoundTag();
        root.put("data", payload);
        root.putInt("DataVersion", data.dataVersion);
        return root;
    }

    static void writeGzip(Path file, CompoundTag root) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (OutputStream os = Files.newOutputStream(tmp);
             DataOutputStream out = new DataOutputStream(new GZIPOutputStream(os))) {
            NBTIO.writeTag(out, root, "");
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }
}
