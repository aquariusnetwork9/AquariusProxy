package com.aquarius.module.impl;

import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.JobReport.State;
import com.aquarius.feature.job.Jobs;
import com.aquarius.feature.routine.Routine;
import com.aquarius.module.api.Module;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.aquarius.Globals.CONFIG;
import static org.junit.jupiter.api.Assertions.*;

public class RoutinesTest {
    private static class Crafter extends Module implements Job {
        @Override public String jobName() { return "AutoCrafter"; }
        @Override public boolean enabledSetting() { return false; }
    }

    private static class Walker extends Module implements Job {
        @Override public String jobName() { return "Travel"; }
        @Override public boolean worksWhileEnabled() { return false; }
        @Override public boolean enabledSetting() { return true; }
    }

    private final Crafter crafter = new Crafter();
    private final Walker walker = new Walker();
    private final List<String> ran = new ArrayList<>();
    private final Routine routine = new Routine();
    private Bot bot = new Bot();

    private class Bot extends Routines {
        @Override List<Job> jobs() { return List.of(crafter, walker); }
        @Override boolean inGame() { return true; }
        @Override boolean walking() { return false; }
        @Override void stopWalking() { }
        @Override String run(String command) {
            ran.add(command);
            try { Thread.sleep(3); } catch (InterruptedException e) { throw new RuntimeException(e); }
            switch (command) {
                case "autocraft on" -> crafter.enable();
                case "autocraft off" -> crafter.disable();
                case "travel to home" -> Jobs.started(walker);
                case "nonsense" -> { return "unknown command"; }
                default -> { }
            }
            return null;
        }
    }

    @BeforeEach
    public void setUp() {
        CONFIG.client.extra.routines.running = "";      // the config file is the one the last run left
        CONFIG.client.extra.routines.job = "";
        CONFIG.client.extra.routines.until = 0;
        CONFIG.client.extra.routines.pausing = false;
        CONFIG.client.extra.routines.routines.put("r", routine);
    }

    @AfterEach
    public void tearDown() {
        bot.stop();
        crafter.disable();
        Jobs.stopped(walker, "");
        CONFIG.client.extra.routines.routines.clear();
    }

    private void steps(String... commands) {
        for (var c : commands) routine.steps.add(new Routine.Step(c));
    }

    private void ticks(int n) {
        for (int i = 0; i < n; i++) bot.tick();
    }

    private State state() { return Jobs.last(bot).state(); }

    @Test
    public void loggingOutAsTheLastStepEndsIt() {
        steps("wait 1s", "disconnect");
        assertNull(bot.start("r", 1));
        ticks(1);
        assertEquals("step 2 of 2, disconnect", Jobs.last(bot).reason());
        bot.onStopped();
        assertEquals(State.FINISHED, state());
        assertFalse(Routines.isRunning());
    }

    @Test
    public void aStepCanHaveSeveralCommands() {
        steps("autocraft clear && autocraft add torch 64 && autocraft on", "disconnect");
        assertNull(bot.start("r", 0));
        ticks(60);
        assertEquals(List.of("autocraft clear", "autocraft add torch 64", "autocraft on"), ran);
        Jobs.finished(crafter, "done", "");
        ticks(60);
        assertTrue(ran.contains("disconnect"));
    }

    @Test
    public void aJobThatGaveUpEarlierIsSwitchedOffFirst() {
        crafter.enable();
        Jobs.failed(crafter, "no torches", "");
        steps("autocraft on", "disconnect");
        assertNull(bot.start("r", 0));
        ticks(200);
        assertEquals(List.of("autocraft off", "autocraft on"), ran);
        assertEquals(State.RUNNING, state());
    }

    @Test
    public void everyStepWaitsForTheJobOfTheLastOne() {
        steps("travel to home", "autocraft add torch 64", "autocraft on", "disconnect");
        assertNull(bot.start("r", 0));
        ticks(500);
        assertEquals(List.of("travel to home"), ran);
        Jobs.finished(new Named("Travel"), "arrived", "");
        ticks(200);
        assertEquals(List.of("travel to home", "autocraft add torch 64", "autocraft on"), ran);
        Jobs.finished(crafter, "all targets met", "64 crafted");
        ticks(200);
        assertEquals(List.of("travel to home", "autocraft add torch 64", "autocraft on", "autocraft off", "disconnect"), ran);
        assertEquals(State.FINISHED, state());
        assertFalse(Routines.isRunning());
        assertFalse(crafter.isEnabled());
    }

    @Test
    public void aJobWithNothingLeftToDoIsDone() {
        steps("autocraft on");
        bot.start("r", 0);
        ticks(5);
        Jobs.waiting(crafter, "a player is nearby");
        ticks(500);
        assertTrue(Routines.isRunning());
        Jobs.idle(crafter, "targets met");
        ticks(5);
        assertEquals(State.FINISHED, state());
        assertFalse(crafter.isEnabled());
    }

    @Test
    public void aFailedStepStopsItOrIsSkipped() {
        steps("autocraft on", "disconnect");
        bot.start("r", 0);
        ticks(5);
        Jobs.failed(crafter, "can't craft more", "");
        ticks(200);
        assertEquals(List.of("autocraft on", "autocraft off"), ran);
        assertEquals(State.FAILED, state());
        assertEquals("step 1 of 2 (autocraft on): AutoCrafter: can't craft more", Jobs.last(bot).reason());

        ran.clear();
        routine.steps.getFirst().skipOnFail = true;
        bot.start("r", 0);
        ticks(5);
        Jobs.failed(crafter, "can't craft more", "");
        ticks(200);
        assertEquals(List.of("autocraft on", "autocraft off", "disconnect"), ran);
        assertEquals(State.FINISHED, state());
        assertTrue(Jobs.last(bot).reason().contains("can't craft more"));
    }

    @Test
    public void aTripCutShortByADisconnectIsDoneAgain() {
        steps("travel to home");
        bot.start("r", 0);
        ticks(5);
        bot.onStopped();
        Jobs.ended(walker, false, "the bot stopped", "");
        assertEquals(State.WAITING, state());
        bot.onStarting();
        ticks(300);
        assertEquals(List.of("travel to home", "travel to home"), ran);
        Jobs.ended(walker, false, "no way there", "");
        ticks(2);
        assertEquals(State.FAILED, state());
    }

    @Test
    public void afterABotRestartItGoesOnWhereItWas() {
        steps("disconnect", "autocraft on", "disconnect");
        bot.start("r", 1);
        ticks(5);
        ran.clear();
        bot = new Bot();                                  // same config, the crafter is on again by itself
        bot.onEnable();
        assertEquals(State.WAITING, state());
        bot.onStarting();
        ticks(300);
        assertEquals(List.of(), ran);
        Jobs.finished(crafter, "all targets met", "");
        ticks(200);
        assertEquals(List.of("autocraft off", "disconnect"), ran);
        assertEquals(State.FINISHED, state());
    }

    @Test
    public void theTimeLimitSwitchesTheStepOff() {
        steps("autocraft on", "autofish on");
        routine.steps.forEach(s -> s.limitSeconds = 10);
        bot.start("r", 0);
        ticks(150);
        assertEquals(List.of("autocraft on"), ran);
        ticks(400);
        assertEquals(List.of("autocraft on", "autocraft off", "autofish on", "autofish off"), ran);
        assertEquals(State.FINISHED, state());
    }

    @Test
    public void roundsWaitsAndStopping() {
        steps("say hi");
        routine.repeat = 3;
        bot.start("r", 0);
        ticks(400);
        assertEquals(3, ran.size());
        assertEquals("3 rounds", Jobs.last(bot).summary());

        routine.steps.clear();
        steps("wait 1h", "autocraft on");
        bot.start("r", 0);
        ticks(300);
        assertEquals(3, ran.size());
        bot.skip();
        ticks(50);
        assertEquals("autocraft on", ran.getLast());
        assertNotNull(bot.start("r", 0));
        assertTrue(bot.stop());
        assertEquals(State.STOPPED, state());
        assertFalse(crafter.isEnabled());
    }

    @Test
    public void somebodySwitchingTheJobOffDyingAndBadCommandsStopIt() {
        steps("autocraft on", "disconnect");
        bot.start("r", 0);
        ticks(5);
        crafter.disable();
        ticks(5);
        assertEquals(State.FAILED, state());
        assertTrue(Jobs.last(bot).reason().endsWith("AutoCrafter was switched off"));

        bot.start("r", 0);
        ticks(5);
        bot.onDeath();
        assertTrue(Jobs.last(bot).reason().endsWith("the bot died"));
        assertFalse(crafter.isEnabled());

        crafter.enable();
        assertNotNull(bot.start("r", 0));
        crafter.disable();
        routine.steps.getFirst().command = "nonsense";
        bot.start("r", 0);
        ticks(5);
        assertTrue(Jobs.last(bot).reason().endsWith("unknown command"));
    }

    private static class Named extends Module implements Job {
        private final String name;
        Named(String name) { this.name = name; }
        @Override public String jobName() { return name; }
        @Override public boolean enabledSetting() { return true; }
    }
}
