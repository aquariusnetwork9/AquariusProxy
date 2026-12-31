package com.aquarius.module.impl;

import com.aquarius.Proxy;
import com.aquarius.command.api.CommandContext;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.event.client.ClientDeathEvent;
import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.JobReport;
import com.aquarius.feature.job.Jobs;
import com.aquarius.feature.routine.Routine;
import com.aquarius.feature.tasks.CommandAction;
import com.aquarius.module.api.Module;
import com.aquarius.util.config.Config;
import com.aquarius.util.math.MathHelper;
import com.github.rfresh2.EventConsumer;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.aquarius.Globals.*;
import static com.github.rfresh2.EventConsumer.of;

/** Runs one {@link Routine} at a time. The place in it is saved, so it goes on after a disconnect or a restart of the bot. */
public class Routines extends Module implements Job {
    private enum Phase { NEXT, WATCH, WAIT }

    private static final int BETWEEN_STEPS_TICKS = 20;
    private static final int AFTER_JOIN_TICKS = 100;
    private static final int NO_JOB_TICKS = 40;
    private static final int MAX_INTERRUPTIONS = 10;
    private static final int STEADY_TICKS = 200;
    private static final Pattern LOGS_OUT = Pattern.compile("(?i)(^|,,)disconnect$");
    private static final Set<String> MAY_DIE = Set.of("Regear", "Trip", "Flight");
    private static final Map<String, String> SWITCH_OFF = Map.ofEntries(
        Map.entry("Miner", "aquariusminer off"),
        Map.entry("AutoCrafter", "autocraft off"),
        Map.entry("Bundle Maker", "bundlemaker off"),
        Map.entry("Enchanter", "enchanter off"),
        Map.entry("Kit Maker", "kitmaker off"),
        Map.entry("Renamer", "rename off"),
        Map.entry("Regear", "regear off"),
        Map.entry("Sorter", "sorter off"),
        Map.entry("Stash Scanner", "stashscanner off"),
        Map.entry("Order Filler", "orderfiller off"),
        Map.entry("Villager Trader", "trader off"),
        Map.entry("Villager Roller", "villagerRoller off"),
        Map.entry("Builder", "litematica stop"),
        Map.entry("Highway Builder", "highway stop"),
        Map.entry("Pearl Drop", "pearldrop stop"),
        Map.entry("Travel", "travel stop"),
        Map.entry("Trip", "elytrapilot stop"),
        Map.entry("Flight", "elytrapilot stop"));

    private String name = "";
    private Phase phase = Phase.NEXT;
    private int settle = BETWEEN_STEPS_TICKS;
    private int quiet;
    private int workedTicks;
    private long stepStart;
    private boolean interrupted;
    private int interruptions;
    private int steadyTicks;
    private long startedAt;
    private final List<String> skipped = new ArrayList<>();

    @Override
    public String jobName() { return "Routine " + name; }

    @Override
    public boolean worksWhileEnabled() { return false; }

    @Override
    public boolean enabledSetting() { return true; }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, e -> tick()),
            of(ClientBotTick.Starting.class, e -> onStarting()),
            of(ClientBotTick.Stopped.class, e -> onStopped()),
            of(ClientDeathEvent.class, e -> onDeath())
        );
    }

    @Override
    public void onEnable() {
        var cfg = cfg();
        if (cfg.running.isEmpty()) return;
        if (!cfg.routines.containsKey(cfg.running)) { cfg.running = ""; return; }
        name = cfg.running;
        settle = AFTER_JOIN_TICKS;
        startedAt = System.currentTimeMillis();
        Jobs.waiting(this, "the bot is offline");
    }

    private static Config.Client.Extra.Routines cfg() {
        return CONFIG.client.extra.routines;
    }

    public static boolean isRunning() {
        return !cfg().running.isEmpty();
    }

    private Routine routine() { return cfg().routines.get(name); }

    private Routine.Step step() { return routine().steps.get(cfg().step); }

    /** Starts at this step (from 0). Returns why it can't, or null. */
    public synchronized @Nullable String start(String routine, int from) {
        var cfg = cfg();
        if (isRunning()) return "`" + cfg.running + "` is running. Stop it first: `routine stop`";
        var r = cfg.routines.get(routine);
        if (r == null) return "No routine called `" + routine + "`";
        if (r.steps.isEmpty()) return "`" + routine + "` has no steps yet";
        if (from < 0 || from >= r.steps.size()) return "`" + routine + "` has " + r.steps.size() + " steps";
        var busy = Jobs.all().stream().filter(JobReport::active).findFirst();
        if (busy.isPresent()) return busy.get().title() + ". Switch it off first";
        name = routine;
        cfg.running = routine;
        cfg.step = from;
        cfg.round = 1;
        cfg.job = "";
        cfg.until = 0;
        phase = Phase.NEXT;
        settle = 0;
        interruptions = 0;
        interrupted = false;
        skipped.clear();
        startedAt = System.currentTimeMillis();
        Jobs.started(this);
        saveConfigAsync();
        return null;
    }

    public synchronized boolean stop() {
        if (!isRunning()) return false;
        endJob();
        clear();
        Jobs.stopped(this, "switched off");
        return true;
    }

    public synchronized boolean skip() {
        if (!isRunning()) return false;
        endJob();
        if (cfg().pausing) nextRound();
        else advance();
        return true;
    }

    private void clear() {
        var cfg = cfg();
        cfg.running = "";
        cfg.job = "";
        cfg.until = 0;
        cfg.pausing = false;
        helpers(null);
        saveConfigAsync();
    }

    /** While it runs, the jobs it starts are part of it and stay quiet. */
    private void helpers(@Nullable String owner) {
        for (var m : jobs()) if (m != this) Jobs.partOf(m, owner);
    }

    List<Job> jobs() {
        return MODULE.getModules().stream().filter(m -> m instanceof Job).map(m -> (Job) m).toList();
    }

    boolean inGame() {
        var player = CACHE.getPlayerCache();
        return !Proxy.getInstance().isInQueue() && player.isAlive()
            && CACHE.getChunkCache().isChunkLoaded(MathHelper.floorI(player.getX()) >> 4, MathHelper.floorI(player.getZ()) >> 4);
    }

    synchronized void onStarting() {
        settle = AFTER_JOIN_TICKS;
        steadyTicks = 0;
        if (isRunning()) Jobs.started(this);
    }

    synchronized void onStopped() {
        if (!isRunning()) return;
        if (phase == Phase.WATCH && cfg().job.isEmpty() && LOGS_OUT.matcher(step().command).find()) {
            advance();
            if (!isRunning()) return;
        }
        interrupted = true;
        Jobs.waiting(this, "the bot is offline or a player controls it");
    }

    synchronized void onDeath() {
        if (!isRunning() || MAY_DIE.contains(cfg().job)) return;
        fail("the bot died");
    }

    synchronized void tick() {
        if (!isRunning() || !inGame()) return;
        if (routine() == null || cfg().step >= routine().steps.size()) { clear(); Jobs.stopped(this, "its steps changed"); return; }
        if (settle > 0) { settle--; return; }
        switch (phase) {
            case NEXT -> begin();
            case WATCH -> watch();
            case WAIT -> { if (System.currentTimeMillis() >= cfg().until) { cfg().until = 0; if (cfg().pausing) nextRound(); else advance(); } }
        }
    }

    private void begin() {
        var cfg = cfg();
        quiet = 0;
        workedTicks = 0;
        Jobs.working(this, "step " + (cfg.step + 1) + " of " + routine().steps.size() + ", " + step().command);
        if (cfg.until > 0) { phase = Phase.WAIT; return; }
        var command = step().command;
        var wait = Routine.waitSeconds(command);
        if (wait != null) {
            cfg.until = System.currentTimeMillis() + wait * 1000L;
            phase = Phase.WAIT;
            saveConfigAsync();
            return;
        }
        helpers(jobName());
        phase = Phase.WATCH;
        interrupted = false;
        var known = cfg.job.isEmpty() ? null : report(cfg.job);
        if (known != null && known.active()) return;       // it went on by itself after the restart
        if (known != null && known.state() == JobReport.State.FINISHED) { endJob(); advance(); return; }
        cfg.job = "";
        switchOffLeftOvers();
        stepStart = System.currentTimeMillis();
        info("{}: step {} of {}: {}", name, cfg.step + 1, routine().steps.size(), command);
        for (var part : Routine.parts(command)) {
            var error = run(part);
            if (error != null) { switchOffLeftOvers(); failStep(error); return; }
        }
    }

    private void watch() {
        var cfg = cfg();
        var step = step();
        var r = cfg.job.isEmpty() ? newest() : report(cfg.job);
        if (r != null && cfg.job.isEmpty()) { cfg.job = r.job(); saveConfigAsync(); }
        if (step.limitSeconds > 0 && ++workedTicks > step.limitSeconds * 20) {
            info("{}: time is up for step {}", name, cfg.step + 1);
            if (cfg.job.isEmpty()) for (var part : Routine.parts(step.command)) if (part.matches("(?i)\\S+ on")) run(part.replaceFirst("(?i)on$", "off"));
            endJob();
            advance();
            return;
        }
        if (r == null) {
            if (walking()) quiet = 0;
            else if (++quiet >= NO_JOB_TICKS && step.limitSeconds == 0) advance();
            return;
        }
        if (r.active()) {
            if (interrupted && ++steadyTicks > STEADY_TICKS) interrupted = false;
            if (Jobs.isIdle(r.job())) { endJob(); advance(); }
            return;
        }
        switch (r.state()) {
            case FINISHED -> { endJob(); advance(); }
            case FAILED -> {
                if (interrupted && ++interruptions <= MAX_INTERRUPTIONS) { again(); return; }
                endJob();
                failStep(r.job() + ": " + r.text());
            }
            default -> {
                if (interrupted && ++interruptions <= MAX_INTERRUPTIONS) again();
                else fail(r.job() + " was switched off");
            }
        }
    }

    private void again() {
        info("{}: step {} was interrupted, once more", name, cfg().step + 1);
        endJob();
        phase = Phase.NEXT;
        settle = BETWEEN_STEPS_TICKS;
    }

    private @Nullable JobReport report(String job) {
        return Jobs.all().stream().filter(r -> r.job().equals(job)).findFirst().orElse(null);
    }

    private @Nullable JobReport newest() {
        return Jobs.all().stream()
            .filter(r -> jobName().equals(r.partOf()) && r.startedAt() >= stepStart)
            .findFirst().orElse(null);
    }

    private void endJob() {
        var job = cfg().job;
        cfg().job = "";
        if (walking()) stopWalking();
        var off = SWITCH_OFF.get(job);
        if (off == null) return;
        var r = report(job);
        boolean on = jobs().stream().anyMatch(j -> j.jobName().equals(job) && j.worksWhileEnabled() && ((Module) j).isEnabled());
        if (on || r != null && r.active()) run(off);
    }

    /** A job that gave up stays switched on, and switching it on again would then do nothing. */
    private void switchOffLeftOvers() {
        for (var j : jobs()) {
            var off = SWITCH_OFF.get(j.jobName());
            if (off != null && j.worksWhileEnabled() && ((Module) j).isEnabled()) run(off);
        }
    }

    boolean walking() { return BARITONE.isActive(); }

    void stopWalking() { BARITONE.stop(); }

    private void advance() {
        cfg().job = "";
        cfg().until = 0;
        interruptions = 0;
        if (cfg().step + 1 < routine().steps.size()) {
            cfg().step++;
            next();
            return;
        }
        var r = routine();
        if (r.repeat > 0 && cfg().round >= r.repeat) {
            done();
            return;
        }
        if (r.pauseSeconds > 0) {
            cfg().step = r.steps.size() - 1;
            cfg().pausing = true;
            cfg().until = System.currentTimeMillis() + r.pauseSeconds * 1000L;
            phase = Phase.WAIT;
            saveConfigAsync();
        } else nextRound();
    }

    private void nextRound() {
        cfg().pausing = false;
        cfg().until = 0;
        cfg().round++;
        cfg().step = 0;
        next();
    }

    private void next() {
        phase = Phase.NEXT;
        settle = BETWEEN_STEPS_TICKS;
        saveConfigAsync();
    }

    private void done() {
        int rounds = cfg().round;
        clear();
        Jobs.finished(this, skipped.isEmpty() ? "every step is done" : "done, but not everything worked: " + String.join("; ", skipped),
            rounds > 1 ? rounds + " rounds" : "");
    }

    private void failStep(String why) {
        if (step().skipOnFail) {
            warn("{}: step {} stopped early, going on: {}", name, cfg().step + 1, why);
            var what = "step " + (cfg().step + 1) + ", " + why;
            if (skipped.size() < 5 && !skipped.contains(what)) skipped.add(what);
            advance();
        } else fail(why);
    }

    private void fail(String why) {
        var where = "step " + (cfg().step + 1) + " of " + routine().steps.size() + " (" + step().command + "): ";
        endJob();
        clear();
        Jobs.failed(this, where + why, "");
    }

    /** Null if it worked, or what the command said. */
    @Nullable String run(String command) {
        var ctx = CommandContext.create(command, new CommandAction.CommandActionSource());
        COMMAND.execute(ctx);
        var embed = ctx.getEmbed();
        if (!ctx.isNoOutput() && !embed.isTitlePresent() && ctx.getMultiLineOutput().isEmpty()) return "unknown command";
        if (!CONFIG.theme.error.color().equals(embed.color())) return null;
        var said = new StringBuilder(embed.isTitlePresent() ? embed.title() : "");
        if (embed.description() != null) said.append(said.isEmpty() ? "" : ", ").append(embed.description());
        for (var f : embed.fields()) said.append(said.isEmpty() ? "" : ", ").append(f.value());
        return said.toString().replace("`", "").replace("\n", " ");
    }

    public synchronized Map<String, Object> state() {
        var cfg = cfg();
        var out = new LinkedHashMap<String, Object>();
        out.put("running", cfg.running);
        if (isRunning()) {
            out.put("step", cfg.step + 1);
            out.put("round", cfg.round);
            out.put("startedAt", startedAt);
            var me = Jobs.last(this);
            var job = cfg.job.isEmpty() ? null : report(cfg.job);
            String doing = me != null && me.state() == JobReport.State.WAITING ? "Waiting: " + me.reason()
                : cfg.until > 0 ? (cfg.pausing ? "Pause before the next round" : "Waiting")
                : job != null && job.active() ? job.title() + (job.reason().isEmpty() ? "" : ": " + job.reason()) : "";
            out.put("doing", doing);
            if (cfg.until > 0) out.put("until", cfg.until);
        }
        var list = new ArrayList<Map<String, Object>>();
        cfg.routines.forEach((id, r) -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("name", id);
            m.put("repeat", r.repeat);
            m.put("pauseSeconds", r.pauseSeconds);
            m.put("steps", r.steps.stream().map(s -> Map.of("command", s.command, "limitSeconds", s.limitSeconds, "skipOnFail", s.skipOnFail)).toList());
            var last = report("Routine " + id);
            if (last != null) m.put("last", last.toMap());
            list.add(m);
        });
        out.put("routines", list);
        return out;
    }
}
