// Written by Claude (GreedyFluids M7b b3); edited by Claude (b4: busy time and region counters; M7d d2: saves; M7f:
// per-region busy time, held steps and edit-batch time for the profile; M8b: heat across the tile's borders).
// Edited by Claude: a region whose values run away (non-finite or implausible) fails as Diverged, marked on its slot
// (2026-11-21).
// Edited by Claude (M8f f2: the budget, a share per player and the forced hold over it; decisions 67, 71, 72).
package dev.brights0ng.meteodyne.airflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

import dev.brights0ng.greedyfluids.region.AirFrame;

/**
 * The air thread (M7b b3): one daemon thread stepping every GreedyFluids region.
 * <ul>
 *   <li><b>Time.</b> A region's simulated time maps to game ticks from the tick it was built:
 *       {@code (tick - start) × 0.05 s}, less any backlog dropped. The server gives the tick ({@link #tick}).</li>
 *   <li><b>Scheduling.</b> Each turn steps the region furthest behind, if it is at least one step behind; with none,
 *       the thread parks until the next tick. Building a region is one turn.</li>
 *   <li><b>Lag cap.</b> A region more than {@link #LAG_CAP_SECONDS} behind drops its backlog (counted).</li>
 *   <li><b>Events.</b> Each region's queue ({@link Slot#post}) is drained just before its next step and handed to the
 *       model in order.</li>
 *   <li><b>Frames.</b> After every step the region's {@link AirFrame} and the tick it stands for go to the slot's
 *       volatile {@link Slot#frame}.</li>
 *   <li><b>Failure.</b> A region that throws, or whose values run away ({@link Model#problem}: non-finite, or out of
 *       {@link AirflowPlausibility}'s band) after a step or at its build, is {@link Status#FAILED} and dropped; a
 *       runaway is a {@link Diverged}, marked on the slot ({@link Slot#diverged}). Its owner rebuilds it with
 *       {@link #replace}, after {@link #backoffTicks} (the manager rebuilds a first runaway at once, without its
 *       saves).</li>
 *   <li><b>Saves (M7d d2).</b> A running region's state is packed ({@link Model#save}) after the step that follows
 *       {@link Slot#requestSave}, when it is retired, and when the thread stops; the saves wait in
 *       {@link #pollSave} for the owner, who writes them on its own thread.</li>
 *   <li><b>Budget (M8f f2; decisions 67, 71, 72).</b> With a {@link #budget} (a share of one core), every second the
 *       thread works out what each region would cost unthrottled (its demand: the mean wall time of its turns
 *       without a forced hold, per step of game time) and, when the demands exceed the budget, shares it by owner
 *       ({@link Slot#owners}: the players and stand-ins keeping the region) with {@link AirflowShares}. A region
 *       given less than its demand is limited: it keeps a balance of the time allowed less the time spent, its
 *       savings capped at {@link #WINDOW_SECONDS} of its allowance. In debt, its next step holds the flow
 *       ({@link Model#holdNextStep}: heat only); in debt by more than half that (held steps cost more than its
 *       allowance), or allowed nothing, it waits, so it lags and drops its backlog past the cap as before.</li>
 * </ul>
 * Pure Java (GreedyFluids, no Minecraft), so the unit tests drive it with fake models through {@link #runOnce}.
 */
public final class AirflowRuntime {

    /** Seconds of game time per tick. */
    public static final double TICK_SECONDS = 0.05;
    /** A region further behind than this drops its backlog, s. */
    public static final double LAG_CAP_SECONDS = 10;
    /** How long the thread parks with nothing to do, at most, ns (a tick or a post wakes it sooner). */
    static final long IDLE_NANOS = 50_000_000L;
    /** M8f f2: a limited region's savings are capped at this much of its allowance, s of wall time. */
    static final double WINDOW_SECONDS = 10;
    /** M8f f2: how often the shares are worked out again, ns. */
    static final long SHARE_NANOS = 1_000_000_000L;
    /** M8f f2: the weight of a turn in a region's mean turn time (as {@link Slot#stepMs}). */
    static final double COST_WEIGHT = 0.1;

    /** A region as the air thread sees it. Everything but construction runs on the air thread. */
    public interface Model {
        /** Applies queued events, in order, at a step boundary. */
        void apply(List<Object> events);

        void step();

        /**
         * M8f f2 (decision 71): the next {@link #step} holds the flow (heat only, on the held velocity), whatever the
         * region's own hold says. Test models may ignore it.
         */
        default void holdNextStep() {
        }

        /** Simulated time since the model was built, s. */
        double time();

        /** One step, s. */
        double dt();

        /** Whether the values are still finite. */
        boolean healthy();

        /**
         * What has run away in the region, as a short description, or null when nothing has (2026-11-21): by default
         * non-finite values ({@link #healthy}); the real region adds temperatures out of {@link AirflowPlausibility}'s
         * band.
         */
        default String problem() {
            return healthy() ? null : "non-finite values";
        }

        /** A frame of the current state (may be null for test models). */
        AirFrame publish();

        int boxes();

        /** What the region has taken in so far (zeros for test models). */
        default Counters counters() {
            return Counters.NONE;
        }

        /** The region's state packed for saving, as of game tick {@code tick} (null: nothing to save). */
        default AirflowSaved.Tile save(long tick) {
            return null;
        }
    }

    /**
     * A region's running totals: edits applied, door toggles, events skipped as desyncs, and the watts set now; for the
     * profile (M7f), the steps the velocity hold kept heat-only, and the edit batches applied with their wall time, ns.
     * {@code exchangedJ} is the heat out through the tile's borders to its running neighbours so far, J (M8b; negative:
     * in from them).
     */
    public record Counters(long edits, long toggles, long desyncs, double watts, long held, long editBatches,
            long editNanos, double exchangedJ) {
        public static final Counters NONE = new Counters(0, 0, 0, 0, 0, 0, 0, 0);
    }

    /** Builds a model, on the air thread. */
    @FunctionalInterface
    public interface Factory {
        Model build();
    }

    public enum Status { PENDING, RUNNING, FAILED, RETIRED }

    /** A region's values ran away ({@link Model#problem}), as opposed to an error in its code or inputs (2026-11-21). */
    public static final class Diverged extends IllegalStateException {
        Diverged(String message) {
            super(message);
        }
    }

    /** A published frame and the game tick it stands for. */
    public record Frame(AirFrame frame, long tick) {
    }

    /** A region's packed state, the game tick it stands for, and the slot it came from. */
    public record Save(Slot slot, AirflowSaved.Tile tile, long tick) {
    }

    /** One region's place on the air thread: its queue, latest frame and counters. */
    public static final class Slot {
        private final long id;
        private final Factory factory;
        private final ConcurrentLinkedQueue<Object> events = new ConcurrentLinkedQueue<>();
        private volatile Status status = Status.PENDING;
        private volatile Frame frame;
        private volatile String failure;
        private volatile int failures;
        private volatile boolean diverged;
        private volatile double lag, stepMs;
        private volatile int boxes;
        private volatile long steps, drops;
        private volatile long busyNanos;
        private volatile Counters counters = Counters.NONE;
        private volatile boolean saveWanted;
        /** M8f f2: who keeps the region (players and stand-ins; none: in its grace), set by the owner. */
        private volatile UUID[] owners = new UUID[0];
        private volatile double demand, allowance;
        private volatile boolean limited;
        private volatile long forced;
        // Air thread only
        private Model model;
        private long startTick;
        private double dropped;
        /** M8f f2: the mean wall time of a turn without a forced hold, ns (NaN before the first); the balance, ns. */
        private double costNs = Double.NaN, balance;
        private long accruedAt;

        private Slot(long id, Factory factory, int failures) {
            this.id = id;
            this.factory = factory;
            this.failures = failures;
        }

        /** Queues an event for the region's next step (dropped once the region failed or retired). */
        public void post(Object event) {
            Status s = status;
            if (s == Status.PENDING || s == Status.RUNNING) {
                events.add(event);
            }
        }

        /** Asks for the region's state to be saved after its next step. */
        public void requestSave() {
            saveWanted = true;
        }

        public long id() {
            return id;
        }

        public Status status() {
            return status;
        }

        /** The latest frame, or null before the region is built. */
        public Frame frame() {
            return frame;
        }

        /** Why the region failed, or null. */
        public String failure() {
            return failure;
        }

        /** Failures of this region and the ones it replaced. */
        public int failures() {
            return failures;
        }

        /** Whether this slot failed because its values ran away ({@link Diverged}), not on an error. */
        public boolean diverged() {
            return diverged;
        }

        /** How far behind game time the region was at its last turn, s. */
        public double lag() {
            return lag;
        }

        /** Mean wall time of an event batch and step, ms (exponential, weight 0.1). */
        public double stepMs() {
            return stepMs;
        }

        public int boxes() {
            return boxes;
        }

        public long steps() {
            return steps;
        }

        /** Wall time the air thread has spent on this region's turns (events, step, frame and saves), ns. */
        public long busyNanos() {
            return busyNanos;
        }

        /** Backlogs dropped by the lag cap. */
        public long drops() {
            return drops;
        }

        /** Events waiting for the next step. */
        public int queued() {
            return events.size();
        }

        /** The region's counters after its last step. */
        public Counters counters() {
            return counters;
        }

        /**
         * M8f f2: sets who keeps the region, players and stand-ins (any thread; none: in its grace, so it takes what
         * the owners leave). A region kept by two shares both their slices.
         */
        public void owners(UUID... ids) {
            owners = ids.clone();
        }

        /** M8f f2: who keeps the region, as last set. */
        public UUID[] owners() {
            return owners.clone();
        }

        /** M8f f2: what the region would cost unthrottled, share of a core, at the last share-out. */
        public double demand() {
            return demand;
        }

        /** M8f f2: the share of a core the region was allowed at the last share-out (its demand when not limited). */
        public double allowance() {
            return allowance;
        }

        /** M8f f2: whether the region was given less than its demand at the last share-out. */
        public boolean limited() {
            return limited;
        }

        /** M8f f2: steps the budget held (heat only) so far. */
        public long forced() {
            return forced;
        }
    }

    private final ConcurrentLinkedQueue<Slot> builds = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Slot> retires = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Save> saves = new ConcurrentLinkedQueue<>();
    private final List<Slot> running = new ArrayList<>();
    private final AtomicLong ids = new AtomicLong();
    private static final AtomicLong RUNTIMES = new AtomicLong();
    private final String threadName = "Meteodyne airflow #" + RUNTIMES.incrementAndGet();
    private final BiConsumer<Slot, Throwable> onFailure;
    private volatile long tick;
    private volatile boolean stopping;
    private volatile Thread thread;
    private volatile long busyNanos;
    /** M8f f2: the budget, share of one core (infinite: none), and how it is shared over the owners' slices. */
    private volatile double budget = Double.POSITIVE_INFINITY;
    private volatile AirflowShares.Rule rule = AirflowShares.Rule.SAME_FRACTION;
    private volatile boolean over;
    private final LongSupplier clock;
    private long sharedAt;
    private boolean shared;

    /** {@code onFailure} hears each failure, on the air thread (slot null for an error of the runtime's own). */
    public AirflowRuntime(BiConsumer<Slot, Throwable> onFailure) {
        this(onFailure, System::nanoTime);
    }

    /** As above, reading wall time from {@code clock}, ns (tests). */
    AirflowRuntime(BiConsumer<Slot, Throwable> onFailure, LongSupplier clock) {
        this.onFailure = onFailure;
        this.clock = clock;
    }

    /** Queues a new region; it is built on the air thread. */
    public Slot create(Factory factory) {
        return enqueue(new Slot(ids.incrementAndGet(), factory, 0));
    }

    /** Retires {@code old} and queues its rebuild, which keeps its failure count (for the backoff). */
    public Slot replace(Slot old, Factory factory) {
        retire(old);
        return enqueue(new Slot(ids.incrementAndGet(), factory, old.failures));
    }

    /** Retires a region: its model is dropped at the air thread's next turn. */
    public void retire(Slot slot) {
        retires.add(slot);
        wake();
    }

    /** The current game tick (server thread, every tick). */
    public void tick(long gameTick) {
        tick = gameTick;
        wake();
    }

    /** How long to wait before rebuilding a region that failed {@code failures} times: 5 s, doubling to 60 s, ticks. */
    public static long backoffTicks(int failures) {
        return Math.min(1200L, 100L << Math.max(0, Math.min(failures - 1, 4)));
    }

    /** Starts the air thread. */
    public synchronized void start() {
        if (thread != null) {
            throw new IllegalStateException("already started");
        }
        stopping = false;
        Thread t = new Thread(this::loop, threadName);
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    /** Stops the air thread and waits for it (at most 5 s). Returns whether it stopped. */
    public synchronized boolean stop() {
        Thread t = thread;
        if (t == null) {
            return true;
        }
        stopping = true;
        LockSupport.unpark(t);
        try {
            t.join(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        thread = null;
        return !t.isAlive();
    }

    /** Whether the air thread is running. */
    public boolean alive() {
        Thread t = thread;
        return t != null && t.isAlive();
    }

    /** Wall time the air thread has spent working (building, stepping, retiring), ns. */
    public long busyNanos() {
        return busyNanos;
    }

    /**
     * M8f f2: sets the budget, the share of one core the air thread's regions may use (any thread; infinite, NaN or 0
     * or less: no limit). It applies from the next share-out, within a second.
     */
    public void budget(double share) {
        budget = share > 0 && !Double.isNaN(share) ? share : Double.POSITIVE_INFINITY;
    }

    /** M8f f2: the budget, share of one core (infinite: none). */
    public double budget() {
        return budget;
    }

    /** M8f f2: sets how the budget is shared over the owners' slices (tests and the profile). */
    void rule(AirflowShares.Rule r) {
        rule = r;
    }

    /** M8f f2: whether the regions wanted more than the budget at the last share-out. */
    public boolean overBudget() {
        return over;
    }

    /** The air thread's name ("Meteodyne airflow #n", one number per runtime). */
    public String threadName() {
        return threadName;
    }

    /** The oldest save not yet taken, or null. */
    public Save pollSave() {
        return saves.poll();
    }

    private Slot enqueue(Slot slot) {
        builds.add(slot);
        wake();
        return slot;
    }

    private void wake() {
        Thread t = thread;
        if (t != null) {
            LockSupport.unpark(t);
        }
    }

    private void loop() {
        while (!stopping) {
            boolean worked;
            long start = clock.getAsLong();
            try {
                worked = runOnce();
            } catch (Throwable e) {
                // runOnce catches each region's own exceptions; this is anything else, kept from killing the thread
                worked = false;
                onFailure.accept(null, e);
            }
            if (worked) {
                busyNanos += clock.getAsLong() - start;
            }
            if (!worked && !stopping) {
                LockSupport.parkNanos(this, IDLE_NANOS);
            }
        }
        for (Slot s : running) {
            save(s);
            s.model = null;
            s.status = Status.RETIRED;
        }
        running.clear();
    }

    /**
     * One turn: retirements, then one build, else one step of the region furthest behind. Returns whether anything
     * was done. The air thread's loop; tests call it directly instead of starting the thread.
     */
    boolean runOnce() {
        boolean worked = false;
        for (Slot s; (s = retires.poll()) != null; ) {
            running.remove(s);
            if (s.model != null && s.status == Status.RUNNING) {
                save(s);
            }
            s.model = null;
            s.events.clear();
            if (s.status != Status.FAILED) {
                s.status = Status.RETIRED;
            }
            worked = true;
        }
        for (Slot b; (b = builds.poll()) != null; ) {
            if (b.status == Status.PENDING) {
                build(b);
                return true;
            }
        }
        long now = tick;
        long wall = clock.getAsLong();
        if (!shared || wall - sharedAt >= SHARE_NANOS) {
            share();
            shared = true;
            sharedAt = wall;
        }
        Slot best = null;
        double bestLag = 0;
        for (Slot s : running) {
            double lag = (now - s.startTick) * TICK_SECONDS - s.dropped - s.model.time();
            if (lag > LAG_CAP_SECONDS) {
                s.dropped += lag;
                s.drops++;
                lag = 0;
            }
            s.lag = lag;
            accrue(s, wall);
            // M8f f2: below STALE's floor (held steps cost more than the allowance), or allowed nothing, it waits
            boolean waits = s.limited && (s.allowance <= 0 || s.balance < -s.allowance * 1e9 * WINDOW_SECONDS / 2);
            if (lag >= s.model.dt() && lag > bestLag && !waits) {
                best = s;
                bestLag = lag;
            }
        }
        if (best == null) {
            return worked;
        }
        step(best);
        return true;
    }

    /**
     * M8f f2: works out each running region's demand and allowance. Owners' demands are their regions' (a region
     * kept by several split evenly between them); within the budget everyone gets theirs, over it
     * {@link AirflowShares#allot} shares it, and regions in their grace share what the owners leave.
     */
    private void share() {
        double b = budget * 1e9;
        Map<UUID, Double> byOwner = new LinkedHashMap<>();
        List<Slot> grace = new ArrayList<>();
        double total = 0;
        for (Slot s : running) {
            double d = demandNs(s);
            total += d;
            UUID[] o = s.owners;
            if (o.length == 0) {
                grace.add(s);
            }
            for (UUID id : o) {
                byOwner.merge(id, d / o.length, Double::sum);
            }
        }
        over = total > b;
        if (!over) {
            for (Slot s : running) {
                s.demand = s.allowance = demandNs(s) / 1e9;
                s.limited = false;
            }
            return;
        }
        UUID[] ids = byOwner.keySet().toArray(new UUID[0]);
        double[] want = new double[ids.length];
        for (int i = 0; i < ids.length; i++) {
            want[i] = byOwner.get(ids[i]);
        }
        double[] got = AirflowShares.allot(want, b, rule);
        Map<UUID, Double> fraction = new LinkedHashMap<>();
        double left = b;
        for (int i = 0; i < ids.length; i++) {
            fraction.put(ids[i], want[i] > 0 ? got[i] / want[i] : 1);
            left -= got[i];
        }
        double[] graceWant = new double[grace.size()];
        for (int i = 0; i < graceWant.length; i++) {
            graceWant[i] = demandNs(grace.get(i));
        }
        double[] graceGot = AirflowShares.allot(graceWant, Math.max(0, left), rule);
        for (Slot s : running) {
            double d = demandNs(s), a;
            UUID[] o = s.owners;
            if (o.length == 0) {
                a = graceGot[grace.indexOf(s)];
            } else {
                a = 0;
                for (UUID id : o) {
                    a += fraction.get(id) * d / o.length;
                }
            }
            s.demand = d / 1e9;
            s.allowance = a / 1e9;
            s.limited = a < d * (1 - 1e-9);
        }
    }

    /** M8f f2: a region's demand, ns of wall time per second: its mean turn per step of game time (0 before one). */
    private static double demandNs(Slot s) {
        return Double.isNaN(s.costNs) ? 0 : s.costNs / s.model.dt();
    }

    /** M8f f2: credits a limited region's balance with its allowance since the last credit (savings capped). */
    private static void accrue(Slot s, long wall) {
        if (!s.limited) {
            s.balance = 0;
        } else {
            double a = s.allowance * 1e9;
            s.balance = Math.min(a * WINDOW_SECONDS, s.balance + a * (wall - s.accruedAt) / 1e9);
        }
        s.accruedAt = wall;
    }

    private void build(Slot s) {
        try {
            Model m = s.factory.build();
            String problem = m.problem();
            if (problem != null) {
                throw new Diverged(problem + " at the build");
            }
            s.model = m;
            s.startTick = tick;
            s.accruedAt = clock.getAsLong();
            s.boxes = m.boxes();
            s.counters = m.counters();
            s.frame = new Frame(m.publish(), s.startTick);
            s.status = Status.RUNNING;
            running.add(s);
        } catch (RuntimeException | StackOverflowError e) {
            fail(s, e);
        }
    }

    private void step(Slot s) {
        try {
            long start = clock.getAsLong();
            boolean hold = s.limited && s.balance < 0; // M8f f2 (decision 71): over its share, the flow holds
            List<Object> events = new ArrayList<>();
            for (Object e; (e = s.events.poll()) != null; ) {
                events.add(e);
            }
            if (!events.isEmpty()) {
                s.model.apply(events);
            }
            if (hold) {
                s.model.holdNextStep();
                s.forced++;
            }
            s.model.step();
            String problem = s.model.problem();
            if (problem != null) {
                throw new Diverged(problem + " after a step");
            }
            double ms = (clock.getAsLong() - start) / 1e6;
            s.stepMs = s.steps == 0 ? ms : 0.9 * s.stepMs + 0.1 * ms;
            s.steps++;
            s.boxes = s.model.boxes();
            s.counters = s.model.counters();
            s.frame = new Frame(s.model.publish(),
                    s.startTick + Math.round((s.model.time() + s.dropped) / TICK_SECONDS));
            if (s.saveWanted) {
                s.saveWanted = false;
                save(s);
            }
            long took = clock.getAsLong() - start;
            s.busyNanos += took; // one writer: the air thread
            if (!hold) {
                s.costNs = Double.isNaN(s.costNs) ? took : (1 - COST_WEIGHT) * s.costNs + COST_WEIGHT * took;
            }
            if (s.limited) {
                s.balance -= took;
            }
        } catch (RuntimeException | StackOverflowError e) {
            fail(s, e);
        }
    }

    /** Packs a running region's state into the save queue; a failure to pack is reported, not fatal to the region. */
    private void save(Slot s) {
        try {
            long at = s.frame == null ? s.startTick : s.frame.tick();
            AirflowSaved.Tile tile = s.model.save(at);
            if (tile != null) {
                saves.add(new Save(s, tile, at));
            }
        } catch (RuntimeException e) {
            onFailure.accept(s, e);
        }
    }

    private void fail(Slot s, Throwable e) {
        running.remove(s);
        s.model = null;
        s.events.clear();
        s.failures++;
        s.diverged = e instanceof Diverged;
        s.failure = e.toString();
        s.status = Status.FAILED;
        onFailure.accept(s, e);
    }
}
