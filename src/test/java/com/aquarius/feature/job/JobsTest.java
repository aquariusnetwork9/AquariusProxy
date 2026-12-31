package com.aquarius.feature.job;

import com.aquarius.event.module.JobEndedEvent;
import com.aquarius.feature.job.JobReport.State;
import com.aquarius.module.api.Module;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.EVENT_BUS;
import static com.github.rfresh2.EventConsumer.of;
import static org.junit.jupiter.api.Assertions.*;

public class JobsTest {
    private static class Worker extends Module implements Job {
        @Override public String jobName() { return "Worker"; }
        @Override public boolean enabledSetting() { return true; }
    }

    private final List<JobEndedEvent> told = new CopyOnWriteArrayList<>();
    private final Worker worker = new Worker();

    @BeforeEach
    public void listen() {
        Jobs.reset();
        EVENT_BUS.subscribe(this, of(JobEndedEvent.class, told::add));
    }

    @AfterEach
    public void leave() {
        EVENT_BUS.unsubscribe(this);
        CONFIG.discord.reportCoords = true;
    }

    private int told() throws InterruptedException {
        Thread.sleep(150);
        return told.size();
    }

    @Test
    public void switchingAModuleOnAndOffIsAJobThatWasStopped() throws Exception {
        worker.enable();
        assertEquals(State.RUNNING, Jobs.last(worker).state());
        worker.disable();
        assertEquals(State.STOPPED, Jobs.last(worker).state());
        assertEquals(0, told());
    }

    @Test
    public void theEndStaysAfterTheModuleIsSwitchedOff() throws Exception {
        worker.enable();
        Jobs.finished(worker, "all targets met", "12 crafted");
        worker.disable();
        assertEquals("all targets met (12 crafted)", Jobs.last(worker).text());
        assertEquals(State.FINISHED, Jobs.last(worker).state());
        assertEquals(1, told());

        worker.enable();
        Jobs.failed(worker, "no anvil", "0 renamed in 0 stacks");
        worker.disable();
        assertEquals("Worker stopped early", Jobs.last(worker).title());
        assertEquals("no anvil", Jobs.last(worker).text());
        assertEquals(List.of(State.FAILED, State.FINISHED), Jobs.ended().stream().map(JobReport::state).toList());
        assertEquals(2, told());
    }

    @Test
    public void waitingKeepsTheStartTime() {
        Jobs.started(worker);
        long since = Jobs.last(worker).startedAt();
        Jobs.waiting(worker, "a player is nearby");
        assertTrue(Jobs.last(worker).active());
        Jobs.started(worker);
        assertEquals(State.RUNNING, Jobs.last(worker).state());
        assertEquals(since, Jobs.last(worker).startedAt());
    }

    @Test
    public void aJobInsideAnotherOneStaysQuiet() throws Exception {
        Jobs.partOf(worker, "Builder");
        worker.enable();
        Jobs.failed(worker, "out of planks", "");
        assertEquals("Builder", Jobs.last(worker).partOf());
        assertEquals(0, told());
        worker.disable();
        Jobs.partOf(worker, null);
        worker.enable();
        Jobs.failed(worker, "out of planks", "");
        assertNull(Jobs.last(worker).partOf());
        assertEquals(1, told());
    }

    @Test
    public void ownRetriesTellANewReasonOnly() throws Exception {
        Jobs.started(worker);
        Jobs.failed(worker, "out of stone", "");
        for (int i = 0; i < 3; i++) {
            Jobs.retrying(worker);
            Jobs.failed(worker, "out of stone", "");
        }
        assertEquals(1, told());
        Jobs.retrying(worker);
        Jobs.failed(worker, "out of glass", "");
        assertEquals(2, told());
        Jobs.started(worker);
        Jobs.failed(worker, "out of glass", "");
        assertEquals(3, told());
        Jobs.retrying(worker);
        Jobs.finished(worker, "out of glass", "");
        assertEquals(4, told());
    }

    @Test
    public void coordinatesStayOutOfMessagesWhenTheUserHidesThem() {
        var text = "the chest at [-120, 64, 9000] wouldn't open, went to 12 70 -30 and [5, 9] with 3 of 12 items, 1.21.4";
        assertEquals(text, JobReport.shareable(text));
        CONFIG.discord.reportCoords = false;
        assertEquals("the chest at [coords hidden] wouldn't open, went to [coords hidden] and [coords hidden] with 3 of 12 items, 1.21.4",
            JobReport.shareable(text));
    }
}
