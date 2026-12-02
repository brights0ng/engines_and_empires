// Written by Claude (GreedyFluids M7b b3); edited by Claude (M7d d2: saves).
// Edited by Claude: runaways are marked Diverged, errors are not (2026-11-21).
// Edited by Claude: the budget, shared by player, with steps that take time on a test clock (M8f f2).
package dev.brights0ng.meteodyne.airflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import dev.brights0ng.greedyfluids.region.AirFrame;
import dev.brights0ng.meteodyne.airflow.AirflowRuntime.Slot;
import dev.brights0ng.meteodyne.airflow.AirflowRuntime.Status;
import org.junit.jupiter.api.Test;

/** GreedyFluids M7b b3: the air thread's scheduling, lag cap, frames, event drain and failures, with fake regions. */
class AirflowRuntimeTest {

    /** A region that only counts: 0.5 s steps, a log of what happened, and a step on which it throws or goes bad. */
    static class Fake implements AirflowRuntime.Model {
        final String name;
        final List<String> log;
        int steps;
        int throwAt = -1, badAt = -1;
        final List<List<Object>> applied = new ArrayList<>();

        Fake(String name, List<String> log) {
            this.name = name;
            this.log = log;
        }

        @Override
        public void apply(List<Object> events) {
            applied.add(List.copyOf(events));
            log.add(name + " apply " + events.size());
        }

        @Override
        public void step() {
            steps++;
            if (steps == throwAt) {
                throw new IllegalStateException("boom");
            }
            log.add(name + " step");
        }

        @Override
        public double time() {
            return steps * 0.5;
        }

        @Override
        public double dt() {
            return 0.5;
        }

        @Override
        public boolean healthy() {
            return steps != badAt;
        }

        @Override
        public AirFrame publish() {
            return null;
        }

        @Override
        public int boxes() {
            return 7;
        }
    }

    /** A fake that can be saved: its tile is empty, and it counts its saves. */
    static final class Saving extends Fake {
        int saves;

        Saving(String name, List<String> log) {
            super(name, log);
        }

        @Override
        public AirflowSaved.Tile save(long tick) {
            saves++;
            return new AirflowSaved.Tile(0, 0, 0, 1, 1, 1, new AirflowSaved.Section[] {
                    new AirflowSaved.Section(tick, new int[0], new float[0])});
        }
    }

    private final List<String> log = new ArrayList<>();
    private final List<Slot> failed = new ArrayList<>();
    private final AirflowRuntime runtime = new AirflowRuntime((s, e) -> failed.add(s));

    private void drain() {
        for (int i = 0; i < 1000 && runtime.runOnce(); i++) {
            // until nothing is left to do
        }
    }

    @Test
    void stepsTheRegionFurthestBehindFirst() {
        Fake a = new Fake("a", log), b = new Fake("b", log);
        runtime.tick(0);
        Slot sb = runtime.create(() -> b);
        assertTrue(runtime.runOnce(), "a build is a turn");
        runtime.tick(10);
        Slot sa = runtime.create(() -> a);
        runtime.runOnce();
        assertEquals(Status.RUNNING, sa.status());
        assertEquals(Status.RUNNING, sb.status());
        runtime.tick(30); // b is 1.5 s behind, a 1.0 s
        runtime.runOnce();
        assertEquals(List.of("b step"), log, "the region furthest behind goes first");
        drain();
        assertEquals(3, b.steps, "b catches up to 1.5 s");
        assertEquals(2, a.steps, "a catches up to 1.0 s");
        assertFalse(runtime.runOnce(), "nothing left once both are within a step");
    }

    @Test
    void framesFollowEveryStepWithTheTickTheyStandFor() {
        Fake a = new Fake("a", log);
        runtime.tick(100);
        Slot s = runtime.create(() -> a);
        runtime.runOnce();
        assertEquals(100, s.frame().tick(), "the built region's first frame is its start tick");
        assertEquals(7, s.boxes());
        runtime.tick(110);
        runtime.runOnce();
        assertEquals(110, s.frame().tick(), "one 0.5 s step is 10 ticks");
        runtime.tick(140);
        runtime.runOnce();
        assertEquals(120, s.frame().tick(), "a frame after every step, not only when caught up");
        drain();
        assertEquals(140, s.frame().tick());
        assertEquals(4, s.steps());
    }

    @Test
    void theLagCapDropsTheBacklog() {
        Fake a = new Fake("a", log);
        runtime.tick(0);
        Slot s = runtime.create(() -> a);
        runtime.runOnce();
        runtime.tick(400); // 20 s behind
        assertFalse(runtime.runOnce(), "past the cap the backlog is dropped, not stepped");
        assertEquals(1, s.drops());
        assertEquals(0, a.steps);
        assertEquals(0, s.lag(), 1e-12);
        runtime.tick(410);
        assertTrue(runtime.runOnce());
        assertEquals(1, a.steps, "only the time since the drop is stepped");
        assertEquals(410, s.frame().tick(), "frames still stand for game ticks after a drop");
        runtime.tick(410 + 199); // 9.95 s behind: under the cap
        drain();
        assertEquals(1, s.drops());
        assertEquals(1 + 19, a.steps);
    }

    @Test
    void eventsDrainInOrderJustBeforeTheNextStep() {
        Fake a = new Fake("a", log);
        runtime.tick(0);
        Slot s = runtime.create(() -> a);
        s.post("one");
        runtime.runOnce(); // the build does not apply anything
        s.post("two");
        s.post("three");
        assertEquals(3, s.queued());
        assertFalse(runtime.runOnce(), "a caught-up region keeps its events for its next step");
        assertTrue(a.applied.isEmpty());
        runtime.tick(10);
        runtime.runOnce();
        assertEquals(List.of(List.of("one", "two", "three")), a.applied);
        assertEquals(List.of("a apply 3", "a step"), log, "applied once, before the step");
        assertEquals(0, s.queued());
        runtime.tick(20);
        runtime.runOnce();
        assertEquals(1, a.applied.size(), "no events, no apply");
    }

    @Test
    void aThrowingRegionFailsAndIsRebuiltWithItsCount() {
        Fake bad = new Fake("bad", log);
        bad.throwAt = 2;
        runtime.tick(0);
        Slot s = runtime.create(() -> bad);
        runtime.runOnce();
        runtime.tick(40);
        drain();
        assertEquals(Status.FAILED, s.status());
        assertEquals(List.of(s), failed);
        assertEquals(1, s.failures());
        assertTrue(s.failure().contains("boom"));
        assertEquals(10, s.frame().tick(), "the last good frame stays");
        s.post("ignored");
        assertEquals(0, s.queued(), "a failed region takes no events");

        Fake good = new Fake("good", log);
        Slot again = runtime.replace(s, () -> good);
        assertEquals(1, again.failures(), "a rebuild keeps the count for its backoff");
        runtime.runOnce();
        assertEquals(Status.RUNNING, again.status());
        assertEquals(Status.FAILED, s.status(), "retiring a failed slot keeps its failure");
        runtime.tick(60);
        drain();
        assertEquals(2, good.steps);
    }

    @Test
    void nonFiniteValuesAndBuildErrorsAreFailures() {
        Fake bad = new Fake("bad", log);
        bad.badAt = 1;
        runtime.tick(0);
        Slot s = runtime.create(() -> bad);
        Slot broken = runtime.create(() -> {
            throw new IllegalArgumentException("no air in the window");
        });
        runtime.runOnce();
        runtime.runOnce();
        assertEquals(Status.FAILED, broken.status());
        assertNull(broken.frame());
        runtime.tick(10);
        drain();
        assertEquals(Status.FAILED, s.status());
        assertTrue(s.failure().contains("non-finite"));
        assertEquals(2, failed.size());
    }

    /** 2026-11-21: a region whose values run away fails as Diverged, marked on its slot; an error is not one. */
    @Test
    void aRunawayIsMarkedDivergedAndAnErrorIsNot() {
        Fake away = new Fake("away", log);
        away.badAt = 1;
        Fake boom = new Fake("boom", log);
        boom.throwAt = 1;
        runtime.tick(0);
        Slot a = runtime.create(() -> away), b = runtime.create(() -> boom);
        runtime.runOnce();
        runtime.runOnce();
        runtime.tick(10);
        drain();
        assertEquals(Status.FAILED, a.status());
        assertTrue(a.diverged());
        assertTrue(a.failure().contains("non-finite values after a step"), a.failure());
        assertEquals(Status.FAILED, b.status());
        assertFalse(b.diverged(), "an error isn't a runaway");
        Slot again = runtime.replace(a, () -> new Fake("fresh", log));
        assertFalse(again.diverged(), "a rebuild starts unmarked");
        assertEquals(1, again.failures(), "and keeps the count");
    }

    /** 2026-11-21: a region whose state has run away when it is built fails there, as Diverged, with no frame. */
    @Test
    void aRunawayAtTheBuildIsDiverged() {
        Slot s = runtime.create(() -> new Fake("restored", log) {
            @Override
            public String problem() {
                return "air at 3e+38 C (box 0)";
            }
        });
        runtime.runOnce();
        assertEquals(Status.FAILED, s.status());
        assertTrue(s.diverged());
        assertTrue(s.failure().contains("at the build"), s.failure());
        assertNull(s.frame());
    }

    @Test
    void aRegionRetiredBeforeItsBuildIsNeverBuilt() {
        AtomicInteger built = new AtomicInteger();
        Slot s = runtime.create(() -> {
            built.incrementAndGet();
            return new Fake("x", log);
        });
        runtime.retire(s);
        drain();
        assertEquals(0, built.get());
        assertEquals(Status.RETIRED, s.status());
    }

    @Test
    void retiringDropsTheRegion() {
        Fake a = new Fake("a", log);
        runtime.tick(0);
        Slot s = runtime.create(() -> a);
        runtime.runOnce();
        runtime.retire(s);
        runtime.tick(100);
        drain();
        assertEquals(Status.RETIRED, s.status());
        assertEquals(0, a.steps);
    }

    @Test
    void backoffDoublesFromFiveSecondsToAMinute() {
        assertEquals(100, AirflowRuntime.backoffTicks(1));
        assertEquals(200, AirflowRuntime.backoffTicks(2));
        assertEquals(400, AirflowRuntime.backoffTicks(3));
        assertEquals(800, AirflowRuntime.backoffTicks(4));
        assertEquals(1200, AirflowRuntime.backoffTicks(5));
        assertEquals(1200, AirflowRuntime.backoffTicks(40));
    }

    @Test
    void aRequestedSaveComesAfterTheNextStepAtItsFramesTick() {
        Saving a = new Saving("a", log);
        runtime.tick(0);
        Slot s = runtime.create(() -> a);
        runtime.runOnce();
        s.requestSave();
        assertNull(runtime.pollSave(), "nothing before a step");
        runtime.tick(10);
        runtime.runOnce();
        AirflowRuntime.Save save = runtime.pollSave();
        assertSame(s, save.slot());
        assertEquals(10, save.tick(), "one 0.5 s step stands for tick 10");
        assertEquals(10, save.tile().sections()[0].tick());
        assertNull(runtime.pollSave(), "one request, one save");
        runtime.tick(20);
        runtime.runOnce();
        assertNull(runtime.pollSave(), "no save unasked");
    }

    @Test
    void retiringOrStoppingSavesARunningRegion() throws InterruptedException {
        Saving a = new Saving("a", log), b = new Saving("b", log);
        runtime.tick(0);
        Slot sa = runtime.create(() -> a);
        runtime.runOnce();
        runtime.retire(sa);
        drain();
        assertSame(sa, runtime.pollSave().slot(), "retiring saves");
        Slot failed = runtime.create(() -> {
            throw new IllegalStateException("never built");
        });
        drain();
        runtime.retire(failed);
        drain();
        assertNull(runtime.pollSave(), "a failed region has nothing to save");
        runtime.start();
        Slot sb = runtime.create(() -> b);
        long until = System.nanoTime() + 5_000_000_000L;
        while (sb.status() != Status.RUNNING && System.nanoTime() < until) {
            Thread.sleep(5);
        }
        assertTrue(runtime.stop());
        assertSame(sb, runtime.pollSave().slot(), "stopping saves what was running");
        assertEquals(1, b.saves);
    }

    @Test
    void theThreadStepsAndStops() throws InterruptedException {
        Fake a = new Fake("a", new ArrayList<>());
        runtime.start();
        runtime.tick(0);
        Slot s = runtime.create(() -> a);
        long until = System.nanoTime() + 5_000_000_000L;
        while (s.status() != Status.RUNNING && System.nanoTime() < until) {
            Thread.sleep(5);
        }
        runtime.tick(20);
        while (s.steps() < 2 && System.nanoTime() < until) {
            Thread.sleep(5);
        }
        assertEquals(2, s.steps(), "the thread catches the region up");
        assertTrue(runtime.alive());
        assertTrue(runtime.stop(), "stop joins the thread");
        assertFalse(runtime.alive());
        assertSame(Status.RETIRED, s.status(), "a stopped runtime drops its regions");
    }

    // M8f f2: the budget

    static final long MS = 1_000_000L, TICK = 50 * MS;

    /** M8f f2: a fake whose steps take wall time on the test's clock: {@code cost} ns, or {@code heldCost} when held. */
    static final class Costly extends Fake {
        final AtomicLong clock;
        final long cost, heldCost;
        boolean holdNext;
        int held;

        Costly(String name, AtomicLong clock, long cost, long heldCost) {
            super(name, new ArrayList<>());
            this.clock = clock;
            this.cost = cost;
            this.heldCost = heldCost;
        }

        @Override
        public void holdNextStep() {
            holdNext = true;
        }

        @Override
        public void step() {
            super.step();
            log.clear();
            clock.addAndGet(holdNext ? heldCost : cost);
            held += holdNext ? 1 : 0;
            holdNext = false;
        }
    }

    /**
     * M8f f2: the air thread on the test clock until {@code until}, ns: the server ticks every 50 ms of wall time, the
     * thread works while it has work and otherwise waits for the next tick. Returns the oldest frame {@code watched}
     * showed at any point, s.
     */
    private static double simulate(AirflowRuntime rt, AtomicLong clock, long until, Slot watched) {
        double oldest = 0;
        while (clock.get() < until) {
            long tick = clock.get() / TICK;
            rt.tick(tick);
            if (watched != null && watched.frame() != null) {
                oldest = Math.max(oldest, (tick - watched.frame().tick()) * AirflowRuntime.TICK_SECONDS);
            }
            if (!rt.runOnce()) {
                clock.set((tick + 1) * TICK);
            }
        }
        return oldest;
    }

    @Test
    void withoutABudgetNothingIsHeld() {
        AtomicLong clock = new AtomicLong();
        AirflowRuntime rt = new AirflowRuntime((s, e) -> failed.add(s), clock::get);
        Costly c = new Costly("c", clock, 400 * MS, 80 * MS);
        Slot s = rt.create(() -> c);
        s.owners(UUID.randomUUID());
        simulate(rt, clock, 30_000 * MS, null);
        assertEquals(0, s.forced());
        assertFalse(s.limited());
        assertEquals(0.8, s.demand(), 0.01, "400 ms per 0.5 s step");
        assertEquals(0, c.held);
    }

    @Test
    void overTheBudgetTheCostlyPlayersRegionHoldsItsFlowAndTheCheapOneStaysFresh() {
        AtomicLong clock = new AtomicLong();
        AirflowRuntime rt = new AirflowRuntime((s, e) -> failed.add(s), clock::get);
        rt.budget(0.5);
        Costly cheap = new Costly("cheap", clock, 10 * MS, 10 * MS), costly = new Costly("costly", clock, 400 * MS,
                80 * MS);
        Slot sa = rt.create(() -> cheap), sb = rt.create(() -> costly);
        sa.owners(UUID.randomUUID());
        sb.owners(UUID.randomUUID());
        simulate(rt, clock, 30_000 * MS, null);
        long busyA = sa.busyNanos(), busyB = sb.busyNanos();
        int held0 = costly.held, steps0 = costly.steps;
        double oldest = simulate(rt, clock, 60_000 * MS, sa);
        assertTrue(rt.overBudget());
        assertFalse(sa.limited(), "the cheap player is within their slice");
        assertEquals(0, sa.forced());
        assertTrue(oldest <= 1.0, "the cheap region's frame stays fresh: " + oldest + " s at worst");
        assertTrue(sb.limited());
        assertEquals(0.48, sb.allowance(), 0.01, "the costly player gets what the cheap one leaves");
        double shareB = (sb.busyNanos() - busyB) / 30e9, shareA = (sa.busyNanos() - busyA) / 30e9;
        assertEquals(0.48, shareB, 0.03, "the costly region keeps to its allowance");
        assertTrue(shareA + shareB <= 0.52, "the thread keeps to the budget: " + (shareA + shareB));
        // 0.48 of a core is 240 ms a 0.5 s step: half its steps full (400 ms) and half held (80 ms)
        double heldShare = (double) (costly.held - held0) / (costly.steps - steps0);
        assertEquals(0.5, heldShare, 0.1, "half its steps hold the flow");
        assertEquals(0, sb.drops(), "held steps keep it in time");
        assertTrue(sb.lag() < 1, "held steps keep it in time: " + sb.lag());
    }

    @Test
    void belowTheFloorARegionLagsAndDropsItsBacklog() {
        AtomicLong clock = new AtomicLong();
        AirflowRuntime rt = new AirflowRuntime((s, e) -> failed.add(s), clock::get);
        rt.budget(0.2);
        Costly cheap = new Costly("cheap", clock, 10 * MS, 10 * MS), costly = new Costly("costly", clock, 400 * MS,
                200 * MS);
        Slot sa = rt.create(() -> cheap), sb = rt.create(() -> costly);
        sa.owners(UUID.randomUUID());
        sb.owners(UUID.randomUUID());
        simulate(rt, clock, 30_000 * MS, null);
        long busyB = sb.busyNanos();
        double oldest = simulate(rt, clock, 90_000 * MS, sa);
        assertTrue(oldest <= 1.0, "the cheap region's frame stays fresh: " + oldest + " s at worst");
        assertEquals(0.18, sb.allowance(), 0.01);
        assertTrue(sb.drops() > 0, "held steps alone cost more than its allowance, so it drops its backlog");
        assertEquals(0.18, (sb.busyNanos() - busyB) / 60e9, 0.03, "and keeps to its allowance");
    }

    @Test
    void aRegionKeptByTwoPlayersHasTwoSlicesAndOneInItsGraceTakesWhatIsLeft() {
        AtomicLong clock = new AtomicLong();
        AirflowRuntime rt = new AirflowRuntime((s, e) -> failed.add(s), clock::get);
        rt.budget(0.6);
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        Costly one = new Costly("one", clock, 400 * MS, 80 * MS), two = new Costly("two", clock, 400 * MS, 80 * MS),
                grace = new Costly("grace", clock, 50 * MS, 50 * MS);
        Slot s1 = rt.create(() -> one), s2 = rt.create(() -> two), sg = rt.create(() -> grace);
        s1.owners(a);
        s2.owners(b, c);
        simulate(rt, clock, 20_000 * MS, null);
        assertEquals(0.2, s1.allowance(), 0.01, "one player's slice: a third of the budget");
        assertEquals(0.4, s2.allowance(), 0.01, "two players' slices");
        assertEquals(0, sg.allowance(), 1e-9, "the owners use the whole budget, so nothing is left for the grace");
        assertTrue(sg.limited());
        long stepsG = grace.steps;
        simulate(rt, clock, 40_000 * MS, null);
        assertEquals(stepsG, grace.steps, "allowed nothing, the region in its grace waits");
    }
}
