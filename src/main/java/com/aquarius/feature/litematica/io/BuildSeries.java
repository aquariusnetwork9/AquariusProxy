package com.aquarius.feature.litematica.io;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public final class BuildSeries {
    private BuildSeries() {}

    public static final String MANIFEST = "series.json";
    public static final String CLAIMS = "claims.json";
    public static final long STALE_MS = 10 * 60_000L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public record Part(int index, String file, int gx, int gz, int band, int x, int y, int z, int sx, int sy, int sz, long blocks) {}

    public static final class Manifest {
        public String source;
        public String name;
        public int sizeX, sizeY, sizeZ;
        public int sectionSize;
        public int targetBlocks;
        public List<String> excluded = new ArrayList<>();
        public int[] area;
        public long totalBlocks;
        public boolean originSet;
        public int originX, originY, originZ;
        public List<Part> parts = new ArrayList<>();
    }

    public static final class Claim {
        public String bot;
        public String state;
        public long heartbeat;
        public long placed;
        public Claim() {}
        Claim(String bot, String state) { this.bot = bot; this.state = state; this.heartbeat = System.currentTimeMillis(); }
    }

    public static final class Claims {
        public Map<Integer, Claim> parts = new LinkedHashMap<>();
    }

    public static void writeManifest(Path dir, Manifest m) throws IOException {
        Files.createDirectories(dir);
        writeAtomic(dir.resolve(MANIFEST), GSON.toJson(m));
    }

    public static Manifest readManifest(Path dir) throws IOException {
        Manifest m = GSON.fromJson(Files.readString(dir.resolve(MANIFEST)), Manifest.class);
        if (m == null || m.parts == null) throw new IOException("bad manifest in " + dir);
        return m;
    }

    private static void writeAtomic(Path p, String s) throws IOException {
        Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
        Files.writeString(tmp, s, StandardCharsets.UTF_8);
        Files.move(tmp, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    public static <T> T withClaims(Path dir, Function<Claims, T> fn) throws IOException {
        Files.createDirectories(dir);
        try (RandomAccessFile raf = new RandomAccessFile(dir.resolve("claims.lock").toFile(), "rw");
             FileChannel ch = raf.getChannel();
             FileLock ignored = ch.lock()) {
            Path f = dir.resolve(CLAIMS);
            Claims c = Files.exists(f) ? GSON.fromJson(Files.readString(f), Claims.class) : null;
            if (c == null) c = new Claims();
            if (c.parts == null) c.parts = new LinkedHashMap<>();
            T out = fn.apply(c);
            writeAtomic(f, GSON.toJson(c));
            return out;
        }
    }

    public static boolean isDone(Claims c, int i) {
        Claim k = c.parts.get(i);
        return k != null && "done".equals(k.state);
    }

    public static boolean isActiveOther(Claims c, int i, String bot, long now) {
        Claim k = c.parts.get(i);
        return k != null && "active".equals(k.state) && !k.bot.equals(bot) && now - k.heartbeat < STALE_MS;
    }

    public static int claim(Path dir, Manifest m, String bot, double wx, double wz) throws IOException {
        return withClaims(dir, c -> {
            long now = System.currentTimeMillis();
            for (var e : c.parts.entrySet()) {
                if (e.getValue().bot.equals(bot) && "active".equals(e.getValue().state)) {
                    e.getValue().heartbeat = now;
                    return e.getKey();
                }
            }
            List<Part> free = new ArrayList<>();
            for (Part p : m.parts) {
                Claim k = c.parts.get(p.index());
                boolean taken = k != null && ("done".equals(k.state) || "active".equals(k.state) && now - k.heartbeat < STALE_MS);
                if (taken) continue;
                boolean lowerDone = true;
                for (Part q : m.parts) if (q.gx() == p.gx() && q.gz() == p.gz() && q.band() < p.band() && !isDone(c, q.index())) { lowerDone = false; break; }
                if (lowerDone) free.add(p);
            }
            if (free.isEmpty()) return -1;
            Part best = null;
            double bestScore = Double.MAX_VALUE;
            for (Part p : free) {
                int near = 0;
                for (var e : c.parts.entrySet()) {
                    if (!isActiveOther(c, e.getKey(), bot, now)) continue;
                    Part q = m.parts.get(e.getKey());
                    int gapX = Math.max(q.x() - (p.x() + p.sx()), p.x() - (q.x() + q.sx()));
                    int gapZ = Math.max(q.z() - (p.z() + p.sz()), p.z() - (q.z() + q.sz()));
                    if (gapX < 8 && gapZ < 8) near++;
                }
                double cx = m.originX + p.x() + p.sx() / 2.0, cz = m.originZ + p.z() + p.sz() / 2.0;
                double score = near * 1e7 + Math.hypot(cx - wx, cz - wz);
                if (score < bestScore) { bestScore = score; best = p; }
            }
            c.parts.put(best.index(), new Claim(bot, "active"));
            return best.index();
        });
    }

    public static void update(Path dir, int part, String bot, String state, long placed) throws IOException {
        withClaims(dir, c -> {
            Claim k = c.parts.get(part);
            if (k == null || !k.bot.equals(bot)) {
                if (k != null && "active".equals(k.state) && System.currentTimeMillis() - k.heartbeat < STALE_MS) return null;
                k = new Claim(bot, state);
                c.parts.put(part, k);
            }
            k.state = state;
            k.heartbeat = System.currentTimeMillis();
            k.placed = placed;
            if ("released".equals(state)) c.parts.remove(part);
            return null;
        });
    }

    public static String summary(Path dir, Manifest m) throws IOException {
        return withClaims(dir, c -> {
            long now = System.currentTimeMillis();
            int done = 0, active = 0;
            long blocksDone = 0;
            StringBuilder who = new StringBuilder();
            for (var e : c.parts.entrySet()) {
                Claim k = e.getValue();
                Part p = e.getKey() < m.parts.size() ? m.parts.get(e.getKey()) : null;
                if ("done".equals(k.state)) { done++; if (p != null) blocksDone += p.blocks(); }
                else if ("active".equals(k.state) && now - k.heartbeat < STALE_MS) {
                    active++;
                    who.append(k.bot).append(" → part ").append(e.getKey() + 1).append(" (").append(k.placed).append('/')
                        .append(p == null ? "?" : p.blocks()).append(")\n");
                }
            }
            return done + "/" + m.parts.size() + " parts done (" + blocksDone + "/" + m.totalBlocks + " blocks), " + active + " active\n" + who;
        });
    }

    // ---------------------------------------------------------------- shared storage view

    public static final String STORAGE = "storage.json";

    /** One storage slot as a bot last saw it: a filled shulker (its contents) or a loose stack. */
    public static final class Slot {
        public int slot;
        public boolean shulker;
        public Map<String, Integer> items = new LinkedHashMap<>();
        public Slot() {}
        public Slot(int slot, boolean shulker, Map<String, Integer> items) { this.slot = slot; this.shulker = shulker; this.items = new LinkedHashMap<>(items); }
    }

    /** What one chest held when a bot last opened it, and when. */
    public static final class ChestView {
        public long seen;
        public String bot;
        /** Slots in the chest window (54 = a double chest; the view covers both halves). */
        public int size;
        public List<Slot> slots = new ArrayList<>();
        public ChestView() {}
        public ChestView(long seen, String bot, int size, List<Slot> slots) { this.seen = seen; this.bot = bot; this.size = size; this.slots = slots; }
    }

    /** What one bot holds (inventory + carried shulkers + ender chest) and what its current part still needs. */
    public static final class BotView {
        public long seen;
        public int part = -1;
        public Map<String, Integer> holding = new LinkedHashMap<>();
        public Map<String, Integer> remaining = new LinkedHashMap<>();
        public BotView() {}
    }

    public static final class StorageView {
        /** "x,y,z" -> the newest view of that chest any bot of the fleet has had. */
        public Map<String, ChestView> chests = new LinkedHashMap<>();
        /** bot name -> what it holds and still needs (for the material check). */
        public Map<String, BotView> bots = new LinkedHashMap<>();
    }

    /** The fleet's shared view of the storage (empty when nobody has written one yet). */
    public static StorageView readStorage(Path dir) throws IOException {
        Path f = dir.resolve(STORAGE);
        if (!Files.exists(f)) return new StorageView();
        try (RandomAccessFile raf = new RandomAccessFile(dir.resolve("storage.lock").toFile(), "rw");
             FileChannel ch = raf.getChannel();
             FileLock ignored = ch.lock()) {
            StorageView v = GSON.fromJson(Files.readString(f), StorageView.class);
            if (v == null) v = new StorageView();
            if (v.chests == null) v.chests = new LinkedHashMap<>();
            return v;
        }
    }

    /** Merge chest views in: each replaces the stored one only if it is newer. */
    public static void writeStorage(Path dir, Map<String, ChestView> views) throws IOException { writeStorage(dir, views, null, null); }

    public static void writeStorage(Path dir, Map<String, ChestView> views, String bot, BotView me) throws IOException {
        Files.createDirectories(dir);
        try (RandomAccessFile raf = new RandomAccessFile(dir.resolve("storage.lock").toFile(), "rw");
             FileChannel ch = raf.getChannel();
             FileLock ignored = ch.lock()) {
            Path f = dir.resolve(STORAGE);
            StorageView v = null;
            try { if (Files.exists(f)) v = GSON.fromJson(Files.readString(f), StorageView.class); } catch (Exception e) { v = null; }
            if (v == null) v = new StorageView();
            if (v.chests == null) v.chests = new LinkedHashMap<>();
            for (var e : views.entrySet()) {
                ChestView old = v.chests.get(e.getKey());
                if (old == null || old.seen <= e.getValue().seen) v.chests.put(e.getKey(), e.getValue());
            }
            if (v.bots == null) v.bots = new LinkedHashMap<>();
            if (bot != null && me != null) v.bots.put(bot, me);
            writeAtomic(f, new Gson().toJson(v));
        }
    }
}
