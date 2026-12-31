package com.aquarius.feature.job;

import com.aquarius.event.module.JobEndedEvent;
import com.aquarius.feature.job.JobReport.State;
import com.aquarius.module.api.Module;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.aquarius.Globals.EVENT_BUS;

/** The last report of every job. A job ends as finished (did what it was asked), failed (needs somebody) or stopped (switched off). */
public final class Jobs {
    private static final int MAX_ENDED = 30;
    private static final Map<String, JobReport> REPORTS = new HashMap<>();
    private static final Deque<JobReport> ENDED = new ArrayDeque<>();
    private static final Map<String, String> PART_OF = new HashMap<>();
    private static final Map<String, String> KNOWN_FAILURE = new HashMap<>();
    private static final Set<String> IDLE = new HashSet<>();

    private Jobs() {}

    public static synchronized void started(Job job) {
        KNOWN_FAILURE.remove(job.jobName());
        run(job);
    }

    /** Another try by the job itself: failing for the same reason again is not announced again. */
    public static synchronized void retrying(Job job) {
        var last = REPORTS.get(job.jobName());
        if (last != null && last.state() == State.FAILED) KNOWN_FAILURE.put(job.jobName(), last.reason());
        run(job);
    }

    private static void run(Job job) {
        var name = job.jobName();
        IDLE.remove(name);
        var last = REPORTS.get(name);
        long since = last != null && last.active() ? last.startedAt() : System.currentTimeMillis();
        REPORTS.put(name, new JobReport(name, State.RUNNING, "", "", "", PART_OF.get(name), since, 0, false));
    }

    public static synchronized void waiting(Job job, String reason) {
        run(job);
        var now = REPORTS.get(job.jobName());
        REPORTS.put(now.job(), new JobReport(now.job(), State.WAITING, reason, "", "", now.partOf(), now.startedAt(), 0, false));
    }

    /** Running, and what it is on. */
    public static synchronized void working(Job job, String on) {
        run(job);
        var now = REPORTS.get(job.jobName());
        REPORTS.put(now.job(), new JobReport(now.job(), State.RUNNING, on, "", "", now.partOf(), now.startedAt(), 0, false));
    }

    /** Waiting, with nothing left to do for now. A routine takes that as done. */
    public static synchronized void idle(Job job, String reason) {
        waiting(job, reason);
        IDLE.add(job.jobName());
    }

    public static synchronized boolean isIdle(String job) {
        return IDLE.contains(job);
    }

    /** Until called with null, the job works for another one, which does the talking. */
    public static synchronized void partOf(Job job, @Nullable String owner) {
        if (owner == null) PART_OF.remove(job.jobName());
        else PART_OF.put(job.jobName(), owner);
    }

    public static <M extends Module & Job> void finished(M module, String reason, String summary) {
        announce(module, end(module, State.FINISHED, reason, summary, ""));
    }

    public static <M extends Module & Job> void failed(M module, String reason, String summary) {
        failed(module, reason, summary, "");
    }

    public static <M extends Module & Job> void failed(M module, String reason, String summary, String detail) {
        announce(module, end(module, State.FAILED, reason, summary, detail));
    }

    /** For jobs that send their own message when they end. */
    public static void ended(Job job, boolean ok, String reason, String summary) {
        EVENT_BUS.postAsync(new JobEndedEvent(end(job, ok ? State.FINISHED : State.FAILED, reason, summary, ""), true));
    }

    public static synchronized void stopped(Job job, String reason) {
        var last = REPORTS.get(job.jobName());
        if (last != null && last.active()) end(job, State.STOPPED, reason, "", "");
    }

    private static synchronized JobReport end(Job job, State state, String reason, String summary, String detail) {
        var name = job.jobName();
        var last = REPORTS.get(name);
        long now = System.currentTimeMillis();
        IDLE.remove(name);
        boolean repeat = reason.equals(KNOWN_FAILURE.remove(name)) && state == State.FAILED;
        boolean didNothing = summary.chars().noneMatch(c -> c >= '1' && c <= '9');
        var report = new JobReport(name, state, reason, didNothing ? "" : summary, detail, PART_OF.get(name),
            last != null && last.active() ? last.startedAt() : now, now, repeat);
        REPORTS.put(name, report);
        ENDED.addFirst(report);
        if (ENDED.size() > MAX_ENDED) ENDED.removeLast();
        return report;
    }

    private static <M extends Module & Job> void announce(M module, JobReport report) {
        boolean ok = report.state() == State.FINISHED;
        if (ok) module.info("Finished: {}", report.text());
        else module.warn("Stopped: {}", report.text());
        if (report.partOf() != null || report.repeat()) return;
        module.inGameAlertActivePlayer((ok ? "<green>Finished: " : "<red>Stopped: ") + report.text());
        EVENT_BUS.postAsync(new JobEndedEvent(report, false));
    }

    public static synchronized @Nullable JobReport last(Job job) {
        return REPORTS.get(job.jobName());
    }

    /** Newest first. */
    public static synchronized List<JobReport> all() {
        var out = new ArrayList<>(REPORTS.values());
        out.sort(Comparator.comparingLong((JobReport r) -> r.endedAt() > 0 ? r.endedAt() : Long.MAX_VALUE)
            .thenComparingLong(JobReport::startedAt).reversed());
        return out;
    }

    /** Everything that ended lately, newest first, also when the same job is at work again. */
    public static synchronized List<JobReport> ended() {
        return List.copyOf(ENDED);
    }

    static synchronized void reset() {
        ENDED.clear();
        REPORTS.clear();
        PART_OF.clear();
        KNOWN_FAILURE.clear();
        IDLE.clear();
    }
}
