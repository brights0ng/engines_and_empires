// Written by Claude (M9b). Edited by Claude: bodies, and stand-ins for the live region (M9c); saves (M9d).
package dev.brights0ng.meteodyne.airflow;

import java.util.List;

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

        /** Whether a body with its feet at world point {@code feet} heats and anchors the world's tiles (M9c). */
        public boolean inWorld(net.minecraft.world.phys.Vec3 feet) {
            return regions.inWorld(feet);
        }

        /** What the airflow debug view would send now: every tile's and ship region's parts. */
        public List<AirflowView.Payload> view() {
            return AirflowView.build(regions);
        }

        /** Stops the manager and the air thread; the engine back to LEGACY. */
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
            Airflow.useForTests(Airflow.Engine.LEGACY);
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
    private double sourceJ, lossJ, advectedJ, deltaJ, worstStepResidual;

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
                s.nearRadius(), s.farGate(), s.outside()));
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
            long t0 = System.nanoTime();
            model.step();
            stepNanos += System.nanoTime() - t0;
            steps++;
            var st = model.region().stats();
            sourceJ += st.sourceEnergy;
            lossJ += st.ambientLoss;
            advectedJ += st.advectedOut;
            deltaJ += st.deltaEnergy;
            if (Double.isFinite(st.energyResidual)) {
                worstStepResidual = Math.max(worstStepResidual, st.energyResidual);
            }
            String problem = model.problem();
            if (problem != null) {
                throw new IllegalStateException("ship region ran away at " + model.time() + " s: " + problem);
            }
        }
        return this;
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
     * The energy budget's residual over the run, relative to its gross terms: |ΔE − (sources − loss − advected out)|
     * over |sources| + |loss| + |advected out| (0 before any step).
     */
    public double residual() {
        double gross = Math.abs(sourceJ) + Math.abs(lossJ) + Math.abs(advectedJ);
        return gross == 0 ? 0 : Math.abs(deltaJ - (sourceJ - lossJ - advectedJ)) / gross;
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
