package com.aquarius.module.impl;

import com.aquarius.discord.Embed;
import com.aquarius.feature.litematica.io.BuildSeries;
import com.aquarius.feature.litematica.io.SchematicReaders;
import com.aquarius.feature.litematica.io.SchematicSplitter;
import com.aquarius.feature.litematica.io.SchematicWriters;
import com.aquarius.feature.litematica.io.Volume;
import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;

final class LitematicaSeries {
    private final LitematicaBuilder b;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "litematica-series");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean toolBusy = new AtomicBoolean();
    private volatile String toolStatus = "";
    private BuildSeries.@Nullable Manifest manifest;
    private int heartbeatTicks = 0;
    private int waitTicks = -1;
    private volatile boolean allDone = false;

    LitematicaSeries(LitematicaBuilder b) {
        this.b = b;
    }

    static Path schematicsDir() {
        return Path.of(CONFIG.client.extra.litematica.schematicsDir);
    }

    boolean active() {
        return !CONFIG.client.extra.litematica.seriesDir.isBlank();
    }

    Path dir() {
        return schematicsDir().resolve(CONFIG.client.extra.litematica.seriesDir);
    }

    String botName() {
        String n = CONFIG.client.extra.litematica.fleetName;
        if (n == null || n.isBlank()) n = CONFIG.authentication.username;
        return n == null || n.isBlank() ? "bot" : n;
    }

    BuildSeries.Manifest manifest() throws java.io.IOException {
        manifest = BuildSeries.readManifest(dir());
        return manifest;
    }

    private java.util.Map<Long, java.util.List<int[]>> partIndex = java.util.Map.of();
    private Set<String> excludedNames = Set.of();
    private String indexKey = "";

    boolean isExcluded(String name) {
        BuildSeries.Manifest m = manifest;
        if (m == null || m.excluded == null) return false;
        if (excludedNames.isEmpty() && !m.excluded.isEmpty()) excludedNames = new HashSet<>(m.excluded);
        return excludedNames.contains(name);
    }

    private int missingTicks = 0;

    boolean protects(int x, int y, int z, String name) {
        BuildSeries.Manifest m = manifest;
        if (m == null || !m.originSet) return false;
        String key = CONFIG.client.extra.litematica.seriesDir + m.originX + "," + m.originY + "," + m.originZ + "/" + m.parts.size();
        if (!key.equals(indexKey)) {
            java.util.Map<Long, java.util.List<int[]>> idx = new java.util.HashMap<>();
            for (BuildSeries.Part p : m.parts) {
                int x0 = m.originX + p.x(), y0 = m.originY + p.y(), z0 = m.originZ + p.z();
                int[] box = {x0, y0, z0, x0 + p.sx() - 1, y0 + p.sy() - 1, z0 + p.sz() - 1};
                for (int cx = x0 >> 4; cx <= box[3] >> 4; cx++) for (int cz = z0 >> 4; cz <= box[5] >> 4; cz++)
                    idx.computeIfAbsent(((long) cx << 32) ^ (cz & 0xFFFFFFFFL), k -> new java.util.ArrayList<>()).add(box);
            }
            partIndex = idx;
            excludedNames = new HashSet<>(m.excluded == null ? java.util.List.of() : m.excluded);
            indexKey = key;
        }
        if (excludedNames.contains(name)) return false;
        var list = partIndex.get(((long) (x >> 4) << 32) ^ ((z >> 4) & 0xFFFFFFFFL));
        if (list == null) return false;
        for (int[] b : list) if (x >= b[0] && y >= b[1] && z >= b[2] && x <= b[3] && y <= b[4] && z <= b[5]) return true;
        return false;
    }

    @Nullable String select(String dirName) {
        var cfg = CONFIG.client.extra.litematica;
        String d = dirName.replace("\\", "/").replaceAll("/+$", "");
        if (d.endsWith("/" + BuildSeries.MANIFEST)) d = d.substring(0, d.length() - BuildSeries.MANIFEST.length() - 1);
        Path p = schematicsDir().resolve(d);
        if (!Files.exists(p.resolve(BuildSeries.MANIFEST))) return "No " + BuildSeries.MANIFEST + " in " + p;
        try {
            manifest = BuildSeries.readManifest(p);
        } catch (Exception e) {
            return e.getMessage();
        }
        cfg.seriesDir = d;
        cfg.seriesPart = -1;
        allDone = false;
        waitTicks = -1;
        return null;
    }

    void off() {
        release();
        CONFIG.client.extra.litematica.seriesDir = "";
        CONFIG.client.extra.litematica.seriesPart = -1;
        manifest = null;
        waitTicks = -1;
    }

    @Nullable String setOrigin(int x, int y, int z) {
        try {
            BuildSeries.Manifest m = manifest();
            m.originX = x;
            m.originY = y;
            m.originZ = z;
            m.originSet = true;
            BuildSeries.writeManifest(dir(), m);
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    @Nullable String preparePart() {
        var cfg = CONFIG.client.extra.litematica;
        try {
            BuildSeries.Manifest m = manifest();
            if (!m.originSet) {
                if (!cfg.originSet) return "Series origin not set. Use `origin <x y z>` (shared by every bot on this series).";
                m.originX = cfg.originX; m.originY = cfg.originY; m.originZ = cfg.originZ; m.originSet = true;
                BuildSeries.writeManifest(dir(), m);
            }
            int idx = BuildSeries.claim(dir(), m, botName(), CACHE.getPlayerCache().getX(), CACHE.getPlayerCache().getZ());
            if (idx < 0) {
                boolean done = BuildSeries.withClaims(dir(), c -> {
                    for (BuildSeries.Part p : m.parts) if (!BuildSeries.isDone(c, p.index())) return false;
                    return true;
                });
                if (done) {
                    allDone = true;
                    return "Every part of the series is done.";
                }
                waitTicks = 600;
                return "WAIT";
            }
            BuildSeries.Part p = m.parts.get(idx);
            String err = b.loadInternal(dir().resolve(p.file()));
            if (err != null) {
                BuildSeries.update(dir(), idx, botName(), "released", 0);
                return err;
            }
            cfg.originX = m.originX + p.x();
            cfg.originY = m.originY + p.y();
            cfg.originZ = m.originZ + p.z();
            cfg.originSet = true;
            cfg.seriesPart = idx;
            waitTicks = -1;
            b.info("Series part {}/{} ({} blocks) at {} {} {}.", idx + 1, m.parts.size(), p.blocks(), cfg.originX, cfg.originY, cfg.originZ);
            return null;
        } catch (Exception e) {
            return "Series error: " + e.getMessage();
        }
    }

    void onComplete(long placed) {
        var cfg = CONFIG.client.extra.litematica;
        int part = cfg.seriesPart;
        if (!active() || part < 0) return;
        try {
            BuildSeries.update(dir(), part, botName(), "done", placed);
        } catch (Exception e) {
            b.warn("Series: couldn't mark part {} done: {}", part + 1, e.toString());
        }
        cfg.seriesPart = -1;
        waitTicks = 40;
    }

    void release() {
        var cfg = CONFIG.client.extra.litematica;
        if (!active() || cfg.seriesPart < 0) return;
        try {
            BuildSeries.update(dir(), cfg.seriesPart, botName(), "released", 0);
        } catch (Exception e) {
            b.warn("Series: couldn't release part: {}", e.toString());
        }
        cfg.seriesPart = -1;
    }

    boolean waiting() {
        return waitTicks >= 0;
    }

    void tick(LitematicaBuilder.Phase phase, long done) {
        if (!active()) return;
        var cfg = CONFIG.client.extra.litematica;
        if (cfg.seriesPart >= 0 && phase != LitematicaBuilder.Phase.IDLE && ++heartbeatTicks >= 600) {
            heartbeatTicks = 0;
            int part = cfg.seriesPart;
            Path d = dir();
            String bot = botName();
            io.execute(() -> {
                try {
                    BuildSeries.update(d, part, bot, "active", done);
                } catch (Exception ignored) {
                }
            });
        }
        if (phase == LitematicaBuilder.Phase.MISSING) {
            if (++missingTicks >= 1200) {
                missingTicks = 0;
                b.info("Series: trying storage again (other bots bring leftovers back).");
                b.start(false);
            }
        } else missingTicks = 0;
        if (waitTicks >= 0 && !allDone && (phase == LitematicaBuilder.Phase.COMPLETE || phase == LitematicaBuilder.Phase.PAUSED)) {
            if (waitTicks-- > 0) return;
            String r = b.startNextPart();
            if (r != null) {
                waitTicks = -1;
                if (allDone) {
                    b.info("Series complete: every part is built.");
                    b.discordNotification(Embed.builder().title("Series complete").description(r).successColor());
                } else b.warn("Series stopped: {}", r);
            }
        }
    }

    @Nullable String materials() {
        if (!active()) return "No series selected.";
        if (!toolBusy.compareAndSet(false, true)) return "Another split/convert is running (" + toolStatus + ")";
        toolStatus = "counting materials";
        io.execute(() -> {
            try {
                BuildSeries.Manifest m = manifest();
                java.util.Map<String, Long> sum = new java.util.TreeMap<>();
                for (BuildSeries.Part p : m.parts) {
                    var s = com.aquarius.feature.litematica.SchematicFormat.load(dir().resolve(p.file()));
                    for (var e : s.materials()) sum.merge(e.item(), (long) e.count(), Long::sum);
                }
                java.util.List<java.util.Map.Entry<String, Long>> list = new java.util.ArrayList<>(sum.entrySet());
                list.sort((a, c) -> Long.compare(c.getValue(), a.getValue()));
                StringBuilder sb = new StringBuilder();
                long total = 0, shulkers = 0;
                for (var e : list) {
                    sb.append(e.getKey()).append(' ').append(e.getValue()).append('\n');
                    total += e.getValue();
                    shulkers += (e.getValue() + 1727) / 1728;
                }
                Files.writeString(dir().resolve("materials.txt"), sb.toString());
                String msg = String.format("%d items of %d kinds (≈%d shulkers) → %s", total, list.size(), shulkers, dir().resolve("materials.txt"));
                toolStatus = msg;
                b.info("Series materials: {}", msg);
            } catch (Throwable e) {
                toolStatus = "materials failed: " + e;
                b.warn("Materials failed: {}", e.toString());
            } finally {
                toolBusy.set(false);
            }
        });
        return null;
    }

    /**
     * Material check for the parts not done yet: what they need against what the fleet has seen in the storage
     * ({@code storage.json}, else {@code local}), and how much of a shortfall could be crafted from what's spare.
     * Runs off the game thread; the result is logged and written to check.txt in the series folder.
     */
    @Nullable String check(java.util.Map<String, Integer> local) {
        if (!active()) return "No series selected.";
        if (!toolBusy.compareAndSet(false, true)) return "Another tool is running (" + toolStatus + ")";
        toolStatus = "checking materials";
        io.execute(() -> {
            try {
                BuildSeries.Manifest m = manifest();
                java.util.Set<Integer> done = new java.util.HashSet<>();
                BuildSeries.withClaims(dir(), c -> { for (BuildSeries.Part p : m.parts) if (BuildSeries.isDone(c, p.index())) done.add(p.index()); return null; });
                java.util.Map<String, Integer> need = new java.util.TreeMap<>();
                java.util.Map<String, Integer> have = new java.util.TreeMap<>();
                var view = BuildSeries.readStorage(dir());
                // a part a bot is on counts with what that bot says it still needs; the bots' holdings count as stock
                long now = System.currentTimeMillis();
                java.util.Map<Integer, BuildSeries.BotView> onPart = new java.util.HashMap<>();
                int botsSeen = 0;
                if (view.bots != null) for (var bv : view.bots.values()) {
                    if (bv == null || now - bv.seen > 120_000) continue;
                    botsSeen++;
                    if (bv.holding != null) bv.holding.forEach((k, v) -> have.merge(k, v, Integer::sum));
                    if (bv.part >= 0 && !done.contains(bv.part) && bv.remaining != null) onPart.put(bv.part, bv);
                }
                for (BuildSeries.Part p : m.parts) {
                    if (done.contains(p.index())) continue;
                    BuildSeries.BotView bv = onPart.get(p.index());
                    if (bv != null) { bv.remaining.forEach((k, v) -> { if (!isExcluded(k)) need.merge(k, v, Integer::sum); }); continue; }
                    var s = com.aquarius.feature.litematica.SchematicFormat.load(dir().resolve(p.file()));
                    for (var e : s.materials()) if (!isExcluded(e.item())) need.merge(e.item(), e.count(), Integer::sum);
                }
                for (var cv : view.chests.values()) if (cv != null && cv.slots != null)
                    for (var sl : cv.slots) if (sl.items != null) sl.items.forEach((k, v) -> have.merge(k, v, Integer::sum));
                String src = "the fleet's storage view (" + view.chests.size() + " chests) + what " + botsSeen + " bot(s) hold";
                if (have.isEmpty()) { have.putAll(local); src = "this bot's storage index"; }
                String msg = LitematicaSupply.checkReport(need, have, src, (m.parts.size() - done.size()) + " part(s) left");
                java.nio.file.Files.writeString(dir().resolve("check.txt"), msg);
                toolStatus = "material check done";
                b.info("Material check: {}", msg);
            } catch (Throwable e) {
                toolStatus = "check failed: " + e;
                b.warn("Material check failed: {}", e.toString());
            } finally {
                toolBusy.set(false);
            }
        });
        return null;
    }

    String status() {
        if (!active()) return "off";
        try {
            BuildSeries.Manifest m = manifest();
            return CONFIG.client.extra.litematica.seriesDir + " — " + BuildSeries.summary(dir(), m)
                + (waiting() ? "(waiting for a free part)" : "");
        } catch (Exception e) {
            return "error: " + e.getMessage();
        }
    }

    @Nullable String resetClaims() {
        try {
            Files.deleteIfExists(dir().resolve(BuildSeries.CLAIMS));
            Files.deleteIfExists(dir().resolve(BuildSeries.STORAGE));   // the fleet's storage view starts over too
            CONFIG.client.extra.litematica.seriesPart = -1;
            allDone = false;
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    // ---------------------------------------------------------------- split / convert tools

    String toolStatus() {
        return toolBusy.get() ? "busy: " + toolStatus : toolStatus;
    }

    record SplitArgs(String file, int blocks, int size, Set<String> exclude, int[] area, SchematicWriters.Format format, String out) {}

    static SplitArgs parseSplit(String raw) {
        String[] tok = raw.trim().split("\\s+");
        StringBuilder file = new StringBuilder();
        int blocks = CONFIG.client.extra.litematica.splitBlocks, size = 0;
        Set<String> exclude = new HashSet<>();
        int[] area = null;
        SchematicWriters.Format fmt = SchematicWriters.Format.LITEMATIC;
        String outName = "";
        for (String t : tok) {
            String l = t.toLowerCase(Locale.ROOT);
            if (l.startsWith("--blocks=")) blocks = Integer.parseInt(l.substring(9));
            else if (l.startsWith("--size=")) size = Integer.parseInt(l.substring(7));
            else if (l.equals("--terrain")) exclude.addAll(SchematicSplitter.TERRAIN);
            else if (l.startsWith("--exclude=")) {
                for (String s : l.substring(10).split(",")) if (!s.isBlank()) exclude.add(s.replace("minecraft:", ""));
            } else if (l.startsWith("--area=")) {
                String[] a = l.substring(7).split(",");
                if (a.length != 4) throw new IllegalArgumentException("--area=x0,z0,x1,z1");
                area = new int[]{Integer.parseInt(a[0]), Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3])};
            } else if (l.startsWith("--format=")) fmt = SchematicWriters.Format.of(l.substring(9));
            else if (l.startsWith("--out=")) outName = SchematicSplitter.sanitize(t.substring(6));
            else {
                if (file.length() > 0) file.append(' ');
                file.append(t);
            }
        }
        return new SplitArgs(file.toString(), blocks, size, exclude, area, fmt, outName);
    }

    @Nullable String split(String raw) {
        SplitArgs a;
        try {
            a = parseSplit(raw);
        } catch (Exception e) {
            return "Bad options: " + e.getMessage();
        }
        Path src = schematicsDir().resolve(a.file());
        if (src.equals(schematicsDir()) || Files.isDirectory(src)) return "Name a schematic file.";
        if (!Files.exists(src)) return "No file " + src;
        if (!toolBusy.compareAndSet(false, true)) return "Another split/convert is running (" + toolStatus + ")";
        toolStatus = "reading " + a.file();
        io.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                Volume v = SchematicReaders.read(src);
                String base = !a.out().isBlank() ? a.out() : SchematicSplitter.sanitize(a.file().replaceFirst("\\.[^.]+$", "")) + "-parts";
                Path out = schematicsDir().resolve(base);
                if (Files.exists(out.resolve(BuildSeries.MANIFEST))) {
                    try (var s = Files.list(out)) {
                        for (Path p : s.toList()) Files.deleteIfExists(p);
                    }
                }
                BuildSeries.Manifest m = SchematicSplitter.split(v, a.file(),
                    new SchematicSplitter.Options(a.blocks(), a.size(), a.area(), a.exclude(), a.format()), out, s -> toolStatus = s);
                String msg = String.format("Split %s into %d parts (sections up to %d wide, %d blocks%s) in %ds → `%s`. Use `litematica series %s`.",
                    a.file(), m.parts.size(), m.sectionSize, m.totalBlocks,
                    a.exclude().isEmpty() ? "" : ", " + a.exclude().size() + " block types excluded",
                    (System.currentTimeMillis() - t0) / 1000, base, base);
                toolStatus = msg;
                b.info(msg);
                b.discordNotification(Embed.builder().title("Schematic split").description(msg).successColor());
            } catch (Throwable e) {
                toolStatus = "split failed: " + e;
                b.warn("Split failed: {}", e.toString());
                b.discordNotification(Embed.builder().title("Split failed").description(e.toString()).errorColor());
            } finally {
                toolBusy.set(false);
            }
        });
        return null;
    }

    @Nullable String convert(String raw) {
        String[] tok = raw.trim().split("\\s+");
        StringBuilder file = new StringBuilder();
        SchematicWriters.Format fmt = null;
        for (String t : tok) {
            if (t.toLowerCase(Locale.ROOT).startsWith("--to=")) {
                try {
                    fmt = SchematicWriters.Format.of(t.substring(5));
                } catch (Exception e) {
                    return e.getMessage();
                }
            } else {
                if (file.length() > 0) file.append(' ');
                file.append(t);
            }
        }
        if (fmt == null) return "Say which format: `--to=litematic`, `--to=nbt` or `--to=schem`";
        Path src = schematicsDir().resolve(file.toString());
        if (src.equals(schematicsDir()) || Files.isDirectory(src)) return "Name a schematic file.";
        if (!Files.exists(src)) return "No file " + src;
        if (!toolBusy.compareAndSet(false, true)) return "Another split/convert is running (" + toolStatus + ")";
        SchematicWriters.Format f = fmt;
        toolStatus = "converting " + file;
        io.execute(() -> {
            try {
                Volume v = SchematicReaders.read(src);
                String base = src.getFileName().toString().replaceFirst("\\.[^.]+$", "");
                Path out = src.resolveSibling(base + f.ext);
                if (out.equals(src)) out = src.resolveSibling(base + "-converted" + f.ext);
                if (f == SchematicWriters.Format.NBT && (v.sizeX > 48 || v.sizeY > 48 || v.sizeZ > 48))
                    b.warn("{} is bigger than 48 blocks on a side: vanilla structure blocks won't load it (the builder and Litematica will).", base);
                var st = SchematicWriters.write(v, SchematicWriters.Box.all(v), out, v.name, f);
                String msg = String.format("Converted %s → %s (%d×%d×%d, %d blocks, %d states, %d block entities, %d entities).",
                    src.getFileName(), out.getFileName(), v.sizeX, v.sizeY, v.sizeZ, st.blocks(), st.paletteSize(), v.tiles.size(), v.entities.size());
                toolStatus = msg;
                b.info(msg);
                b.discordNotification(Embed.builder().title("Schematic converted").description(msg).successColor());
            } catch (Throwable e) {
                toolStatus = "convert failed: " + e;
                b.warn("Convert failed: {}", e.toString());
            } finally {
                toolBusy.set(false);
            }
        });
        return null;
    }
}
