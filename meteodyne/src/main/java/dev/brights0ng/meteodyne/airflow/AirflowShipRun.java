// Written by Claude (M9b). Edited by Claude: bodies, and stand-ins for the live region (M9c); saves; a big ship's
// regions stepped together, their borders read from each other (M9d); world tiles anchored for a test, and recorded (M9e); stops back on AIRFLOW (M9f).
package dev.brights0ng.meteodyne.airflow;

import java.util.List;

import dev.brights0ng.greedyfluids.region.AirFrame;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * Game tests of ships' air regions (GreedyFluids M9b), from outside this package: the AIRFLOW engine started for a
 * test ({@link #start}), and a ship's region stepped on the calling thread ({@link #of}), a copy built from the very
 * spec the manager built the live one from, so a test reads minutes of game time at once and its energy budget step by
 * step (the live region runs on the air thread in real time).
 */
public final class AirflowShipRun {

    /** The AIRFLOW engine for one test: the manager running, with no tiles anchored; {@link #stop} undoes it. */
    public static final class Session {
        private final AirflowRegions regions;
        private final boolean opened;
        private boolean stopped;

        private Session(AirflowRegions regions, boolean opened) {
            this.regions = regions;
            this.opened = opened;
        }

        public AirflowShipRegions ships() {
            return regions.ships();
        }

        public AirflowRuntime runtime() {
            return regions.runtime();
        }

        /** Puts a stand-in at world point {@code feet} (a body for a ship's region when it is aboard). */
        public void standIn(String name, net.minecraft.world.phys.Vec3 feet) {
            regions.addStandIn(name, feet);
        }

        public void removeStandIn(String name) {
            regions.removeStandIn(name);
        }

        /** Anchors the world's tiles at world point {@code p} (M9e; null: none again, as {@link #start} leaves it). */
        public void anchorAt(net.minecraft.world.phys.Vec3 p) {
            regions.anchors(l -> p == null ? List.of() : List.of(p));
        }

        /** Starts recording into {@code dir} (M9e: the ships' regions go into its background dump too). */
        public void record(java.nio.file.Path dir) {
            regions.record(dir);
        }

        /** Stops the recording, writing it out (M9e). */
        public void stopRecording() {
            regions.stopRecording();
        }

        /** Whether a body with its feet at world point {@code feet} heats and anchors the world's tiles (M9c). */
        public boolean inWorld(net.minecraft.world.phys.Vec3 feet) {
            return regions.inWorld(feet);
        }

        /** What the airflow debug view would send now: every tile's and ship region's parts. */
        public List<AirflowView.Payload> view() {
            return AirflowView.build(regions);
        }

        /** Stops the manager and the air thread; the engine back to AIRFLOW, a game-test server's (M9f). */
        public void stop() {
            if (stopped) {
                return;
            }
            stopped = true;
            AirflowRegions.useForTests(null);
            regions.stop();
            if (opened) {
                AirflowSections.close(regions.level());
            }
            Airflow.useForTests(Airflow.Engine.AIRFLOW); // M9f: a game-test server's engine
        }
    }

    /** Switches to AIRFLOW and starts a manager for {@code level} with no world tiles (no anchors). */
    public static Session start(ServerLevel level) {
        Airflow.useForTests(Airflow.Engine.AIRFLOW);
        AirflowRegions regions = new AirflowRegions(level);
        regions.anchors(l -> List.of());
        boolean opened = AirflowSections.get(level) == null;
        regions.start();
        AirflowRegions.useForTests(regions);
        return new Session(regions, opened);
    }

    /**
     * The saved offset of a plot block's air in its chunk, decayed to now, C (M9d), or NaN when its chunk holds none:
     * what a ship region saved there.
     */
    public static double saved(ServerLevel level, BlockPos p) {
        net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunkNow(p.getX() >> 4,
                p.getZ() >> 4);
        if (chunk == null || !chunk.hasData(AirflowContent.CHUNK_DATA)) {
            return Double.NaN;
        }
        AirflowSaved.Section s = chunk.getData(AirflowContent.CHUNK_DATA).section(p.getY() >> 4);
        if (s == null) {
            return Double.NaN;
        }
        return s.offset(((p.getY() & 15) * 16 + (p.getZ() & 15)) * 16 + (p.getX() & 15), false, level.getGameTime());
    }

    private final AirflowRegionModel model;
    private final AirflowRegionModel.Spec spec;
    private double background;
    private long steps, stepNanos;
    private double sourceJ, lossJ, advectedJ, deltaJ, exchangedJ, worstStepResidual;
    /** Its latest frame, for the runs beside it ({@link #together}). */
    private AirFrame latest;

    private AirflowShipRun(AirflowRegionModel.Spec spec) {
        this.spec = spec;
        this.model = AirflowRegionModel.build(spec);
        this.background = spec.backgroundT();
    }

    /** A copy of the ship's region as last built, with the wind {@code (windX, windZ)} instead of its own, m/s. */
    public static AirflowShipRun of(AirflowShipRegions.Region r, double windX, double windZ) {
        AirflowRegionModel.Spec s = r.spec();
        if (s == null) {
            throw new IllegalStateException("ship region " + r.id() + " is not built");
        }
        return new AirflowShipRun(new AirflowRegionModel.Spec(s.x0(), s.y0(), s.z0(), s.nx(), s.ny(), s.nz(),
                s.sections(), s.table(), s.backgroundT(), windX, windZ, s.sourceCells(), s.sourceWatts(),
                s.sourceLimits(), s.saved(), s.now(), s.lattice(), s.tops(), s.kappa(), s.sourceRadius(),
                s.nearRadius(), s.farGate(), s.outside(), s.faces()));
    }

    /** A run of a spec built here, as {@link AirflowShipRegions#wholeSpec}'s (M9d). */
    public static AirflowShipRun of(AirflowRegionModel.Spec spec) {
        return new AirflowShipRun(spec);
    }

    /**
     * Steps a ship's regions together until simulated time {@code seconds} (M9d), one step each in turn, each reading
     * the latest frames of the runs beside it across its cut faces as the air thread does.
     */
    public static void together(double seconds, AirflowShipRun... runs) {
        for (AirflowShipRun r : runs) {
            r.latest = r.model.publish();
            int[] a = r.box();
            r.model.neighbours(side -> {
                List<AirflowBorders.Beside> out = new java.util.ArrayList<>();
                for (AirflowShipRun n : runs) {
                    int[] b = n.box();
                    if (n != r && n.latest != null && AirflowShipCells.touches(a, b, side)) {
                        out.add(new AirflowBorders.Beside(n.latest, b[0] - a[0], b[1] - a[1], b[2] - a[2]));
                    }
                }
                return out;
            });
        }
        boolean behind = true;
        while (behind) {
            behind = false;
            for (AirflowShipRun r : runs) {
                if (r.time() < seconds - 1e-9) {
                    r.step();
                    r.latest = r.model.publish();
                    behind = true;
                }
            }
        }
    }

    /**
     * The runs' combined energy budget's residual (M9d), relative to its gross terms, with no exchange terms: what one
     * run's borders send out the others' take in, so their sum closes as an uncut region's does.
     */
    public static double combinedResidual(AirflowShipRun... runs) {
        double source = 0, loss = 0, advected = 0, delta = 0;
        for (AirflowShipRun r : runs) {
            source += r.sourceJ;
            loss += r.lossJ;
            advected += r.advectedJ;
            delta += r.deltaJ;
        }
        double gross = Math.abs(source) + Math.abs(loss) + Math.abs(advected);
        return gross == 0 ? 0 : Math.abs(delta - (source - loss - advected)) / gross;
    }

    /** Sends the outside air: background, C, and wind, m/s (plot frame). */
    public AirflowShipRun weather(double backgroundT, double windX, double windZ) {
        background = backgroundT;
        model.apply(List.of(new AirflowRegionModel.Weather(backgroundT, windX, windZ)));
        return this;
    }

    /**
     * Sends the bodies at plot points {@code middles} (each body's middle), {@link AirflowSources#PLAYER_WATTS} each,
     * as the live region is sent them; none clears them.
     */
    public AirflowShipRun bodies(List<net.minecraft.world.phys.Vec3> middles) {
        double[] xyzw = new double[middles.size() * 4];
        for (int i = 0; i < middles.size(); i++) {
            net.minecraft.world.phys.Vec3 m = middles.get(i);
            xyzw[i * 4] = m.x - spec.x0();
            xyzw[i * 4 + 1] = m.y - spec.y0();
            xyzw[i * 4 + 2] = m.z - spec.z0();
            xyzw[i * 4 + 3] = AirflowSources.PLAYER_WATTS;
        }
        model.apply(List.of(new AirflowRegionModel.Bodies(xyzw)));
        return this;
    }

    /** Steps until simulated time {@code seconds}; throws if anything runs away. */
    public AirflowShipRun until(double seconds) {
        while (model.time() < seconds - 1e-9) {
            step();
        }
        return this;
    }

    private void step() {
        long t0 = System.nanoTime();
        model.step();
        stepNanos += System.nanoTime() - t0;
        steps++;
        var st = model.region().stats();
        sourceJ += st.sourceEnergy;
        lossJ += st.ambientLoss;
        advectedJ += st.advectedOut;
        deltaJ += st.deltaEnergy;
        exchangedJ += st.exchangeOut;
        if (Double.isFinite(st.energyResidual)) {
            worstStepResidual = Math.max(worstStepResidual, st.energyResidual);
        }
        String problem = model.problem();
        if (problem != null) {
            throw new IllegalStateException("ship region ran away at " + model.time() + " s: " + problem);
        }
    }

    /** Heat out through its cut faces' EXCHANGE cells so far, J (M9d; negative: in from the runs beside it). */
    public double exchanged() {
        return exchangedJ;
    }

    /** Whether its box holds a plot block (M9d). */
    public boolean contains(BlockPos p) {
        int x = p.getX() - spec.x0(), y = p.getY() - spec.y0(), z = p.getZ() - spec.z0();
        return x >= 0 && y >= 0 && z >= 0 && x < spec.nx() && y < spec.ny() && z < spec.nz();
    }

    public double time() {
        return model.time();
    }

    /** The background now, C. */
    public double background() {
        return background;
    }

    /** The temperature at a plot block's centre, C (an OUTSIDE or solid cell: the background). */
    public double t(BlockPos p) {
        return model.region().sampleT(p.getX() - spec.x0() + 0.5, p.getY() - spec.y0() + 0.5, p.getZ() - spec.z0() + 0.5);
    }

    /** The air's speed at a plot block's centre, m/s (0 in a solid or OUTSIDE). */
    public double speed(BlockPos p) {
        double[] v = new double[3];
        if (!model.region().sampleVelocity(p.getX() - spec.x0() + 0.5, p.getY() - spec.y0() + 0.5,
                p.getZ() - spec.z0() + 0.5, v)) {
            return 0;
        }
        return Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
    }

    /** Whether a plot block's cell is OUTSIDE in the region. */
    public boolean outside(BlockPos p) {
        int x = p.getX() - spec.x0(), y = p.getY() - spec.y0(), z = p.getZ() - spec.z0();
        return spec.outside() != null && x >= 0 && y >= 0 && z >= 0 && x < spec.nx() && y < spec.ny() && z < spec.nz()
                && spec.outside()[(y * spec.nz() + z) * spec.nx() + x];
    }

    /**
     * The energy budget's residual over the run, relative to its gross terms: |ΔE − (sources − loss − advected out −
     * exchanged out)| over |sources| + |loss| + |advected out| + |exchanged out| (0 before any step; nothing is
     * exchanged but by a big ship's tiles, M9d).
     */
    public double residual() {
        double gross = Math.abs(sourceJ) + Math.abs(lossJ) + Math.abs(advectedJ) + Math.abs(exchangedJ);
        return gross == 0 ? 0 : Math.abs(deltaJ - (sourceJ - lossJ - advectedJ - exchangedJ)) / gross;
    }

    /** The worst one step's own relative residual (GreedyFluids' {@code StepStats.energyResidual}). */
    public double worstStepResidual() {
        return worstStepResidual;
    }

    /** The budget's terms so far, J: sources, loss to ambient, advected out, change. */
    public double[] budget() {
        return new double[] {sourceJ, lossJ, advectedJ, deltaJ};
    }

    /** Edits and events skipped as desyncs. */
    public long desyncs() {
        return model.desyncs();
    }

    public int boxes() {
        return model.boxes();
    }

    public long steps() {
        return steps;
    }

    /** The mean wall time of a step, ms. */
    public double stepMs() {
        return steps == 0 ? 0 : stepNanos / 1e6 / steps;
    }

    public int[] box() {
        return new int[] {spec.x0(), spec.y0(), spec.z0(), spec.nx(), spec.ny(), spec.nz()};
    }
}
