// Written by Claude (GreedyFluids M8c c2); edited by Claude (c2: the REF run and error against it; the hybrid gate CGD1, CGD2;
// A': the source-velocity radius CGS2–CGS24 and CGSB4, CGSB8; its shapes, cap and band; the lone campfire;
// time-averaged error and REFTWIN; c3: DEFAULT is the contrast gate with R 12, BG the old default, the alternatives gone;
// c4: the weather sent, per 10 s; M8e: the fixed walls' surface, FILM and CONV, and the air's mean and hottest at the
// end; M8e4: FILM and CONV gone with the surface choice, K0 and K3 for the keep-fine radius, OMEGA12 for the heat
// sweeps' relaxation; M8f f0: step time by phase, and boxes and error by distance from players and stand-ins).
// Edited by Claude (M8f f1: the far-tier levers FARR*, FARG*, FARF*, FARALL*, readers from the recording's bodies, and the
// far tier's 30 s time-averaged error; the quiet-air floor FARQ*).
// Edited by Claude (M8f f2: STALE* and SLOW* on a share of the 1 °C far tier's step time, decision 64).
// Edited by Claude (M9e: SHIP, a ship's region with the tiers it was recorded with).
package dev.brights0ng.meteodyne.airflow;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import dev.brights0ng.greedyfluids.grid.CellGrid3D;
import dev.brights0ng.greedyfluids.refine.AdaptiveMesh3D;
import dev.brights0ng.greedyfluids.region.AirRegion;
import dev.brights0ng.greedyfluids.solve.Background3D;
import dev.brights0ng.meteodyne.airflow.AirflowBackgroundLog.Entry;
import dev.brights0ng.meteodyne.airflow.AirflowCells.Cell;
import dev.brights0ng.meteodyne.airflow.AirflowReplayTest.Variant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * GreedyFluids M8c c2 (report-only; Bright's desktop): the wind levers on a replayed region. The default model and one
 * model per lever step in lockstep on the same recorded inputs ({@link AirflowReplayTest}'s replay: same spec, events
 * and input variant), so every difference in temperature is the lever's.
 * <ul>
 *   <li>DEFAULT: Meteodyne's region as it runs (the reference): since M8c c3 the contrast gate with the
 *       source-velocity radius at its default, 12 cells;</li>
 *   <li>TWIN: DEFAULT with its remesh cadence shifted by 16 steps: the noise floor any lever's drift is read against;</li>
 *   <li>BG: the thermal gate measures departure from the background (D3's gate before M8c c3);</li>
 *   <li>CG: the contrast gate alone (radius 0);</li>
 *   <li>CGS2 … CGS24: the contrast gate with the source-velocity radius at 2–24 cells (5 s linger);</li>
 *   <li>GATE05, GATE10: the thermal gate at 0.5 and 1 °C instead of 0.25 (W2);</li>
 *   <li>EPSU1, EPSU2: the velocity indicator's threshold at 1 and 2 m/s instead of 0.5 (W3);</li>
 *   <li>HOLDFLOW: the hold's flow test tolerates 50 % instead of 25 % (W4);</li>
 *   <li>K0, K3 (M8e): keep-fine cubes of radius 0 (none) or 3 around lava and magma facing air, against DEFAULT's 1;</li>
 *   <li>OMEGA12 (M8e4): the heat sweeps over-relaxed at 1.2 (W12, D3's default from M6e3 until the runaway fix of
 *       2026-11-21), against DEFAULT's plain sweeps (1.0);</li>
 *   <li>REFTWIN: REF with its remesh cadence shifted by 16 steps: how far two equally fine runs drift apart, the floor
 *       under any error against REF;</li>
 *   <li>REF: no thermal gate and no velocity hold: velocity refines everywhere and steps every step (the M7a
 *       reference check's REF). With it, each lever's error against REF is reported beside its drift from DEFAULT, so a
 *       lever docks no accuracy when its error is no larger than DEFAULT's.</li>
 * </ul>
 * Per 10 s and lever: core % (air-thread wall time per game second), boxes, held %, and the drift from DEFAULT over the
 * fluid cells (mean and 99th percentile of |ΔT|, and the mean over sheltered and partly following air). Per 10 s for
 * DEFAULT (W0): where velocity counts under the thermal gate, and how far the air sits from its background, by class
 * (OPEN, NEAR_GROUND, PARTIAL, SHELTERED; see {@link AirflowReplayTest}).
 * <p>M8f f0 (report-only): per lever, the step time by phase over the summary (the library's step statistics, with
 * the model's own work outside the mesh step as "region") and the mean cost of full and held steps; and per radius r
 * (8, 16, 24, 32 blocks) from the nearest player or stand-in (the recording's body heat), the share of air within r,
 * the share of boxes whose centre lies beyond r, and the error against REF within r (mean, p99, indoor mean) and beyond
 * it (mean, indoor mean): decision 66's two tiers.
 * <p>M8f f1 (report-only): the far-tier levers. Each reads the recording's players and stand-ins as readers at the near
 * tier's radius, 16 blocks (decision 69; none until the first are sent, so the whole region starts far), and beyond it:
 * <ul>
 *   <li>FARR4, FARR0: the source-velocity radius 4 or 0 instead of 12;</li>
 *   <li>FARG05, FARG10: the thermal gate 0.5 or 1 °C instead of 0.25;</li>
 *   <li>FARF2, FARF4: no box finer than 2 or 4 cells where the cells allow it;</li>
 *   <li>FARALL2, FARALL4: radius 0, gate 1 °C and the floor 2 or 4 together.</li>
 *   <li>FARQ2, FARQ4: the floor 2 or 4 only in quiet far air (where velocity doesn't count under the gate);
 *       FARQ2G10, FARQ4G10: the same with the far gate at 1 °C, which makes more air quiet.</li>
 * </ul>
 * With REF, the far tier's worst 30 s time-averaged error (mean, indoor mean; cells beyond 16 blocks at each window's
 * end) is reported beside the 10 s bins.
 * <p>M8f f2 (report-only; decision 64): over budget. STALE75, STALE50, STALE33 and SLOW75, SLOW50, SLOW33 run the 1 °C
 * far tier (FARG10, decision 70; added ahead of them when absent) on 75, 50 or 33 % of FARG10's own step time, measured
 * over the last 10 s. STALE steps in lockstep, and over its share its next step holds the flow (heat only, on the
 * held velocity). SLOW steps only while its share lasts and its clock is at least a step behind game time; more than
 * 10 s behind, it drops the backlog, as the runtime does. Every table scores each run as read: its field now against
 * the others' at the same game time.
 * <p>M9e (report-only): SHIP, a ship's region as the server runs it: the near tier's radius and far gate it was
 * recorded with (a version 2 dump; 16 blocks and 1 °C by default) and the recording's bodies as readers. DEFAULT and
 * TWIN are the same region untiered.
 * <p>Runs only with {@code -Pmeteodyne.airflowLevers=<names, comma-separated>} (DEFAULT and TWIN always run) and
 * {@code -Pmeteodyne.airflowReplay=<background.gfbg>}, {@code -Pmeteodyne.airflowReplayRegions=<one id>}; optional
 * {@code -Pmeteodyne.airflowReplayVariants=<one input variant>} (RECORDED, or WIND with
 * {@code -Pmeteodyne.airflowReplayWindSpeed}) and {@code -Pmeteodyne.airflowReplayFrom=<recording second>} (the summary
 * covers bins from it on; default 60 s after the build). {@code -Pmeteodyne.airflowReplayCampfire=centre} (or
 * {@code x,z}) adds a lit campfire (10 kW) on the ground of that column at the build, in every model. Writes
 * {@code build/reports/airflow-replay/levers-<region>-<variant>[-campfire].md}.
 */
@EnabledIfSystemProperty(named = "meteodyne.airflowLevers", matches = ".+")
class AirflowLeverReplayTest {

    enum Lever { DEFAULT, TWIN, BG, CG, CGS2, CGS4, CGS8, CGS12, CGS16, CGS24, GATE05, GATE10, EPSU1, EPSU2, HOLDFLOW,
        K0, K3, OMEGA12, FARR4, FARR0, FARG05, FARG10, FARF2, FARF4, FARALL2, FARALL4, FARQ2, FARQ4, FARQ2G10, FARQ4G10,
        STALE75, STALE50, STALE33, SLOW75, SLOW50, SLOW33, SHIP, REFTWIN, REF }

    /** M8f f1: the near tier's radius, blocks (decision 69). */
    static final double TIER_RADIUS = 16;

    /** M8f f1: whether a lever reads the recording's bodies as readers (the far-tier levers; f2's run on FARG10). */
    static boolean tiered(Lever lever) {
        return lever.name().startsWith("FAR") || f2(lever) || lever == Lever.SHIP;
    }

    /** M8f f2: whether a lever runs on a share of FARG10's step time (STALE*, SLOW*). */
    static boolean f2(Lever lever) {
        return lever.name().startsWith("STALE") || slow(lever);
    }

    /** M8f f2: whether an f2 lever runs a slow clock (SLOW*) rather than a stale flow (STALE*). */
    static boolean slow(Lever lever) {
        return lever.name().startsWith("SLOW");
    }

    /** M8f f2: an f2 lever's share of FARG10's step time (its name's number, %). */
    static double share(Lever lever) {
        return Integer.parseInt(lever.name().replaceAll("\\D", "")) / 100.0;
    }

    /**
     * M8f f2: a share's balance (step time allowed less spent) is held within ± the share of what FARG10 spent over
     * this span, s: 20 steps at the region's 0.5 s. A costly step (a remesh) stays owed until the share has paid for
     * it, and neither a quiet spell's savings nor a debt the share can't pay (a held step costs more than it) carries
     * on past 10 s of FARG10's work.
     */
    static final double LEDGER_SECONDS = 10;

    /** M9e: the near tier's radius a tiered lever reads its readers at: SHIP's as recorded (else 16), blocks. */
    static double radius(Lever lever, AirflowBackgroundLog.Region build) {
        return lever == Lever.SHIP && build.nearRadius() > 0 ? build.nearRadius() : TIER_RADIUS;
    }

    /** M9e: SHIP's far gate: as recorded (else 1 °C, decision 70). */
    static double shipGate(AirflowBackgroundLog.Region build) {
        return build.nearRadius() > 0 && !Double.isNaN(build.farGate()) ? build.farGate() : 1.0;
    }

    /** M8f f1: a Bodies send's positions (x, y, z, watts packed) as readers (x, y, z packed), region metres. */
    static double[] readers(double[] xyzw) {
        double[] r = new double[xyzw.length / 4 * 3];
        for (int i = 0; i < xyzw.length / 4; i++) {
            System.arraycopy(xyzw, 4 * i, r, 3 * i, 3);
        }
        return r;
    }

    /**
     * The keep-fine cube radius around fixed walls facing air a lever builds its region with, cells (M8e); negative:
     * the recording's table (the library's default, 1).
     */
    static int keepFine(Lever lever) {
        return switch (lever) {
            case K0 -> 0;
            case K3 -> 3;
            default -> -1;
        };
    }

    /** A''s linger after a heat source goes, s (decision 34). */
    static final double SOURCE_LINGER = AdaptiveMesh3D.DEFAULT_SOURCE_VELOCITY_LINGER;
    /** The lone campfire's power, W (Meteodyne's lit campfire). */
    static final double CAMPFIRE_WATTS = 10_000;
    /** M8f f0: the phases {@link Run#phaseMs} books, in order. */
    static final String[] PHASES = {"advect", "damp+buoy", "project", "heat", "indicators", "remesh", "other", "region"};
    /** M8f f0: the radii the distance split reports, blocks from the nearest player or stand-in. */
    static final int[] RADII = {8, 16, 24, 32};

    static void apply(Lever lever, AdaptiveMesh3D m) {
        switch (lever) {
            case TWIN -> m.setCadencePhaseForTesting(16);
            case BG -> m.setGateMode(AdaptiveMesh3D.GateMode.BACKGROUND);
            case CG -> m.setSourceVelocityRadius(0, SOURCE_LINGER);
            case CGS2, CGS4, CGS8, CGS12, CGS16, CGS24 ->
                    m.setSourceVelocityRadius(Integer.parseInt(lever.name().substring(3)), SOURCE_LINGER);
            case GATE05 -> m.setThermalVelocityGate(0.5);
            case GATE10 -> m.setThermalVelocityGate(1.0);
            case EPSU1 -> m.setVelocityThreshold(1.0);
            case EPSU2 -> m.setVelocityThreshold(2.0);
            case HOLDFLOW -> m.setAdaptiveHold(0.5, AirRegion.HOLD_DELTA_T);
            case OMEGA12 -> m.setThermalRelaxation(1.2);
            case FARR4 -> m.setFarTier(4, Double.NaN, 1);
            case FARR0 -> m.setFarTier(0, Double.NaN, 1);
            case FARG05 -> m.setFarTier(-1, 0.5, 1);
            case FARG10 -> m.setFarTier(-1, 1.0, 1);
            case FARF2 -> m.setFarTier(-1, Double.NaN, 2);
            case FARF4 -> m.setFarTier(-1, Double.NaN, 4);
            case FARALL2 -> m.setFarTier(0, 1.0, 2);
            case FARALL4 -> m.setFarTier(0, 1.0, 4);
            case FARQ2 -> m.setFarTier(-1, Double.NaN, 2, true);
            case FARQ4 -> m.setFarTier(-1, Double.NaN, 4, true);
            case FARQ2G10 -> m.setFarTier(-1, 1.0, 2, true);
            case FARQ4G10 -> m.setFarTier(-1, 1.0, 4, true);
            case STALE75, STALE50, STALE33, SLOW75, SLOW50, SLOW33 -> m.setFarTier(-1, 1.0, 1); // M8f f2: FARG10's
            case REF, REFTWIN -> {
                m.setThermalVelocityGate(Double.NaN);
                m.setVelocityHold(AirRegion.HOLD_REFRESH, 0, AirRegion.HOLD_WAKE);
                if (lever == Lever.REFTWIN) {
                    m.setCadencePhaseForTesting(16);
                }
            }
            default -> { }
        }
        if (tiered(lever)) {
            m.setReaders(new double[0], TIER_RADIUS); // M8f f1: all far until the first bodies are sent
        }
    }

    /** One lever's run and what it has gathered over the summary's bins. */
    private static final class Run {
        final Lever lever;
        final AirflowRegionModel model;
        long wall, held0;
        int steps;
        long boxSum;
        double coreSum, boxesSum, heldSum, worstMean, worstP99, worstIndoor, errMean, errP99, errIndoor;
        int bins;
        /** Time-averaged error (M8c c2): per-cell sums over the current window and the whole summary. */
        double[] sumWindow, sumAll;
        int samplesWindow, samplesAll;
        double avgMean, avgP99, avgIndoor, allMean, allP99, allIndoor;
        /** M8f f1: the far tier's worst 30 s time-averaged error against REF: mean, indoor mean. */
        double avgFarMean, avgFarIndoor;
        /** M8f f0: step time by phase over the summary, ms (in {@code PHASES}' order); full and held steps, wall time. */
        final double[] phaseMs = new double[PHASES.length];
        long fullSteps, heldStepsCounted, fullNanos, heldNanos;
        /** M8f f0: per radius, boxes beyond it summed over bins; worst-bin error against REF within and beyond it. */
        final double[] boxesBeyond = new double[RADII.length];
        double boxesCounted;
        final double[][] errNear = new double[RADII.length][3], errFar = new double[RADII.length][3];
        /**
         * M8f f2: the share's balance (step time allowed less spent, ns); SLOW's dropped time, s, and queued events;
         * the model time of the last full step (the flow's); over the summary, step time and steps, forced holds,
         * drops and seconds dropped, and the clock lag and flow age as read, s.
         */
        int drops;
        double credit, dropped, droppedSeconds, flowTime, lagSum, lagMax, ageSum, ageMax;
        long tookCounted, stepsCounted, forcedCounted, ageSamples;
        final List<Object> queue = new ArrayList<>();

        Run(Lever lever, AirflowRegionModel model) {
            this.lever = lever;
            this.model = model;
            held0 = model.region().mesh().heldSteps();
        }

        /** M8f f2: one step, booked (f0's phases when counting); returns its wall time, ns. */
        long step(boolean counting) {
            AdaptiveMesh3D mesh = model.region().mesh();
            long heldBefore = mesh.heldSteps();
            long t0 = System.nanoTime();
            model.step();
            long took = System.nanoTime() - t0;
            boolean held = mesh.heldSteps() > heldBefore;
            wall += took;
            steps++;
            boxSum += model.boxes();
            if (!held) {
                flowTime = model.time();
            }
            if (counting) {
                phases(took, held);
                tookCounted += took;
                stepsCounted++;
            }
            return took;
        }

        /** M8f f2: one iteration's clock lag behind game time {@code game} and the flow's age as read, s. */
        void age(double game) {
            double lag = Math.max(0, game - dropped - model.time()), age = lag + model.time() - flowTime;
            lagSum += lag;
            lagMax = Math.max(lagMax, lag);
            ageSum += age;
            ageMax = Math.max(ageMax, age);
            ageSamples++;
        }

        /** M8f f0: books one counted step's phases from the library's statistics. */
        void phases(long nanos, boolean held) {
            var s = model.region().stats();
            phaseMs[0] += s.advectMs;
            phaseMs[1] += s.dampBuoyMs;
            phaseMs[2] += s.projectMs;
            phaseMs[3] += s.heatMs + s.gradientMs;
            phaseMs[4] += s.indicatorMs;
            phaseMs[5] += s.remeshMs;
            phaseMs[6] += s.otherMs;
            phaseMs[7] += nanos * 1e-6 - s.ms;
            if (held) {
                heldStepsCounted++;
                heldNanos += nanos;
            } else {
                fullSteps++;
                fullNanos += nanos;
            }
        }

        /** M8f f0: one counted bin's boxes beyond each radius, and its error against REF within and beyond it. */
        void split(double[] bodies, byte[][] near, byte[][] far, float[] truthAir) {
            var g = model.region().mesh().graph();
            int n = g.boxCount();
            boxesCounted += n;
            for (int b = 0; b < n; b++) {
                double d = nearest(bodies, g.boxX0(b) + g.boxSx(b) / 2.0, g.boxY0(b) + g.boxSy(b) / 2.0,
                        g.boxZ0(b) + g.boxSz(b) / 2.0);
                for (int k = 0; k < RADII.length; k++) {
                    if (d > RADII[k]) {
                        boxesBeyond[k]++;
                    }
                }
            }
            if (truthAir == null) {
                return;
            }
            float[] air = model.region().thermalState().airArray();
            for (int k = 0; k < RADII.length; k++) {
                double[] a = drift(truthAir, air, near[k]), f = drift(truthAir, air, far[k]);
                for (int i = 0; i < 3; i++) {
                    errNear[k][i] = Math.max(errNear[k][i], a[i]);
                    errFar[k][i] = Math.max(errFar[k][i], f[i]);
                }
            }
        }
    }

    @Test
    void levers() throws IOException {
        Path file = Path.of(System.getProperty("meteodyne.airflowReplay"));
        int id = Integer.parseInt(System.getProperty("meteodyne.airflowReplayRegions").split(",")[0].trim());
        Variant variant = Variant.valueOf(System.getProperty("meteodyne.airflowReplayVariants", "RECORDED")
                .split(",")[0].trim());
        List<Lever> levers = new ArrayList<>(List.of(Lever.DEFAULT, Lever.TWIN));
        for (String s : System.getProperty("meteodyne.airflowLevers").split(",")) {
            Lever l = Lever.valueOf(s.trim());
            if (!levers.contains(l)) {
                levers.add(l);
            }
        }
        if (levers.stream().anyMatch(AirflowLeverReplayTest::f2)) {
            levers.remove(Lever.FARG10); // M8f f2: FARG10 steps first in each iteration, as the shares' measure
            levers.add(2, Lever.FARG10);
        }
        AirflowBackgroundLog.Dump dump = AirflowBackgroundLog.read(file);
        List<Entry> events = new ArrayList<>();
        for (Entry e : dump.entries()) {
            if (e.id() == id) {
                events.add(e);
            }
        }
        assertTrue(!events.isEmpty() && events.get(0) instanceof AirflowBackgroundLog.Region, "no region " + id);
        AirflowBackgroundLog.Region build = (AirflowBackgroundLog.Region) events.get(0);
        long end = events.get(events.size() - 1).tick();
        for (Entry x : events) {
            if (x instanceof AirflowBackgroundLog.Retire) {
                end = x.tick();
            }
        }
        double life = (end - build.tick()) / 20.0, startSecond = (build.tick() - dump.startTick()) / 20.0;
        double from = Double.parseDouble(System.getProperty("meteodyne.airflowReplayFrom",
                Double.toString(startSecond + 60)));

        Cell[] palette = new Cell[build.palette().length];
        for (int i = 0; i < palette.length; i++) {
            palette[i] = AirflowReplayTest.cell(build.palette()[i], "code" + i);
        }
        int nx = build.nx(), ny = build.ny(), nz = build.nz();
        List<Run> runs = new ArrayList<>();
        for (Lever l : levers) {
            AirflowRegionModel.Spec spec = AirflowReplayTest.spec(build, palette, variant);
            if (keepFine(l) >= 0) {
                spec = spec.withTable(spec.table().withFixedKeepFine(keepFine(l)));
            }
            AirflowRegionModel m = AirflowRegionModel.build(spec);
            apply(l, m.region().mesh());
            if (l == Lever.SHIP) { // M9e: the tiers it was recorded with
                m.region().mesh().setFarTier(-1, shipGate(build), 1);
                m.region().mesh().setReaders(new double[0], radius(l, build));
            }
            runs.add(new Run(l, m));
        }
        String fireTag = "";
        String fire = System.getProperty("meteodyne.airflowReplayCampfire");
        if (fire != null && !fire.isBlank()) {
            int fx = nx / 2, fz = nz / 2;
            if (!fire.trim().equals("centre")) {
                String[] p = fire.split(",");
                fx = Integer.parseInt(p[0].trim());
                fz = Integer.parseInt(p[1].trim());
            }
            int fy = 0;
            for (int y = ny - 1; y >= 0; y--) {
                if (palette[build.cells()[(y * nz + fz) * nx + fx] & 0xFF].kind() != AirflowCells.Kind.AIR) {
                    fy = y + 1;
                    break;
                }
            }
            assertTrue(fy < ny, "no air above the ground at " + fx + ", " + fz);
            for (Run r : runs) {
                r.model.apply(List.<Object>of(new AirflowRegionModel.SourceChange(fx, fy, fz, CAMPFIRE_WATTS, Double.NaN)));
            }
            fireTag = "-campfire";
            System.out.printf(Locale.ROOT, "campfire at %d, %d, %d%n", fx, fy, fz);
        }
        Run ref = runs.get(0);
        // M8f f2: FARG10 is the shares' measure; what it spent over the last 10 s bounds a share's balance
        Run budget = runs.stream().filter(x -> x.lever == Lever.FARG10).findFirst().orElse(null);
        long[] budgetRing = new long[(int) Math.max(1, Math.round(LEDGER_SECONDS / ref.model.dt()))];
        int budgetAt = 0;
        long budgetWindow = 0;
        Cell[] now = new Cell[nx * ny * nz];
        for (int c = 0; c < now.length; c++) {
            now[c] = palette[build.cells()[c] & 0xFF];
        }
        List<String> censusRows = new ArrayList<>(), binRows = new ArrayList<>();
        int next = 1, sampleTick = 0;
        double binEnd = AirflowReplayTest.BIN;
        // M8c c4: the weather as last sent (the lattice's range, °C, and the wind's speed, m/s), reported per 10 s
        double[] weather = weatherOf(build.weather().lattice(), build.weather().windX(), build.weather().windZ());
        // M8f f0: the players and stand-ins as last sent (region metres and watts, packed), and the distance split's sums
        double[] bodies = null;
        boolean anyBodies = false;
        double[] withinSum = new double[RADII.length];
        int splitBins = 0;
        while (ref.model.time() < life) {
            List<Object> due = new ArrayList<>();
            while (next < events.size() && (events.get(next).tick() - build.tick()) / 20.0 <= ref.model.time()) {
                if (events.get(next) instanceof AirflowBackgroundLog.Weather w) {
                    weather = weatherOf(w.lattice(), w.windX(), w.windZ());
                }
                if (events.get(next) instanceof AirflowBackgroundLog.Bodies b) {
                    bodies = b.xyzw();
                    anyBodies |= b.xyzw().length > 0;
                    for (Run r : runs) {
                        if (tiered(r.lever)) {
                            r.model.region().mesh().setReaders(readers(b.xyzw()), radius(r.lever, build)); // M8f f1
                        }
                    }
                }
                Object event = AirflowReplayTest.event(events.get(next++), nx, nz, now, build, variant);
                if (event != null) {
                    due.add(event);
                }
            }
            boolean counting = startSecond + ref.model.time() >= from; // M8f f0
            long budgetTook = 0; // M8f f2: FARG10's step this iteration, ns
            for (Run r : runs) {
                if (f2(r.lever)) {
                    shareStep(r, due, ref.model.time(), budgetTook, budgetWindow, counting); // after DEFAULT's step
                    continue;
                }
                if (!due.isEmpty()) {
                    r.model.apply(due);
                }
                long took = r.step(counting);
                if (r == budget) {
                    budgetTook = took;
                    budgetWindow += took - budgetRing[budgetAt];
                    budgetRing[budgetAt] = took;
                    budgetAt = (budgetAt + 1) % budgetRing.length;
                }
            }
            if (counting) {
                for (Run r : runs) {
                    r.age(ref.model.time());
                }
            }
            if (startSecond + ref.model.time() >= from && ++sampleTick % 2 == 0) {
                for (Run r : runs) {
                    float[] air = r.model.region().thermalState().airArray();
                    if (r.sumWindow == null || r.sumWindow.length != air.length) {
                        r.sumWindow = new double[air.length];
                        r.sumAll = new double[air.length];
                    }
                    for (int c = 0; c < air.length; c++) {
                        r.sumWindow[c] += air[c];
                        r.sumAll[c] += air[c];
                    }
                    r.samplesWindow++;
                    r.samplesAll++;
                }
                if (runs.get(0).samplesWindow >= AVERAGE_WINDOW) {
                    byte[] cls = AirflowReplayTest.classes(ref.model.region().grid(), ref.model.region().background());
                    averageError(runs, cls, farOnly(cls, bodies, ref.model.region().grid(), nx, ny, nz), false);
                }
            }
            if (ref.model.time() < binEnd - 1e-9) {
                continue;
            }
            double second = startSecond + binEnd;
            boolean counted = second >= from;
            byte[] classes = AirflowReplayTest.classes(ref.model.region().grid(), ref.model.region().background());
            float[] refAir = ref.model.region().thermalState().airArray();
            Run truth = runs.stream().filter(x -> x.lever == Lever.REF).findFirst().orElse(null);
            float[] truthAir = truth == null ? null : truth.model.region().thermalState().airArray();
            censusRows.add(census(second, ref.model, classes, refAir));
            // M8f f0: the distance split (decision 66's tiers) over the counted bins
            byte[][] near = new byte[RADII.length][], far = new byte[RADII.length][];
            if (counted) {
                float[] dist = distances(bodies, ref.model.region().grid(), nx, ny, nz);
                int fluid = 0;
                int[] within = new int[RADII.length];
                for (int k = 0; k < RADII.length; k++) {
                    near[k] = classes.clone();
                    far[k] = classes.clone();
                }
                for (int c = 0; c < classes.length; c++) {
                    if (classes[c] < 0) {
                        continue;
                    }
                    fluid++;
                    for (int k = 0; k < RADII.length; k++) {
                        if (dist[c] <= RADII[k]) {
                            far[k][c] = -1;
                            within[k]++;
                        } else {
                            near[k][c] = -1;
                        }
                    }
                }
                for (int k = 0; k < RADII.length; k++) {
                    withinSum[k] += fluid == 0 ? 0 : 100.0 * within[k] / fluid;
                }
                splitBins++;
            }
            StringBuilder row = new StringBuilder(String.format(Locale.ROOT, "| %.0f | %.1f to %.1f, %.1f |", second,
                    weather[0], weather[1], weather[2]));
            for (Run r : runs) {
                double core = 100 * r.wall * 1e-9 / AirflowReplayTest.BIN, boxes = (double) r.boxSum / Math.max(1, r.steps);
                double held = 100.0 * (r.model.region().mesh().heldSteps() - r.held0) / Math.max(1, r.steps);
                double[] drift = r == ref ? new double[3] : drift(refAir, r.model.region().thermalState().airArray(),
                        classes);
                row.append(String.format(Locale.ROOT, " %.2f / %.0fk / %.0f / %.3f, %.2f |", core, boxes / 1000, held,
                        drift[0], drift[1]));
                double[] err = truthAir == null ? new double[3]
                        : drift(truthAir, r.model.region().thermalState().airArray(), classes);
                if (counted) {
                    r.errMean = Math.max(r.errMean, err[0]);
                    r.errP99 = Math.max(r.errP99, err[1]);
                    r.errIndoor = Math.max(r.errIndoor, err[2]);
                    r.coreSum += core;
                    r.boxesSum += boxes;
                    r.heldSum += held;
                    r.worstMean = Math.max(r.worstMean, drift[0]);
                    r.worstP99 = Math.max(r.worstP99, drift[1]);
                    r.worstIndoor = Math.max(r.worstIndoor, drift[2]);
                    r.bins++;
                    r.split(bodies, near, far, truthAir);
                }
                r.wall = 0;
                r.steps = 0;
                r.boxSum = 0;
                r.held0 = r.model.region().mesh().heldSteps();
            }
            binRows.add(row.toString());
            binEnd += AirflowReplayTest.BIN;
        }
        averageError(runs, AirflowReplayTest.classes(ref.model.region().grid(), ref.model.region().background()), null, true);

        String name = "levers-" + id + "-" + variant
                + (variant == Variant.WIND ? String.format(Locale.ROOT, "%.0f", AirflowReplayTest.WIND_SPEED) : "")
                + fireTag;
        List<String> out = new ArrayList<>();
        out.add(String.format(Locale.ROOT, "# Wind levers on a replay: region %d, %s (GreedyFluids M8c c2, report-only)",
                id, variant == Variant.WIND ? "wind " + AirflowReplayTest.WIND_SPEED + " m/s" : variant.toString()));
        out.add("");
        out.add(String.format(Locale.ROOT, "Every lever steps in lockstep with DEFAULT on the same inputs; the summary covers "
                + "recording seconds %.0f–%.0f. Drift: |ΔT| from DEFAULT over fluid cells, °C (worst 10 s bin): volume "
                + "mean, 99th percentile, and the mean over sheltered and partly following air. TWIN (DEFAULT with "
                + "its remesh cadence shifted) is the noise floor.", from, startSecond + life));
        if (build.outside() != null) { // M9e
            out.add("");
            out.add(String.format(Locale.ROOT, "A ship's region (M9e): recorded with the near tier's radius %.0f blocks and "
                    + "the far gate %.2f °C; SHIP runs them, DEFAULT and TWIN run untiered.", build.nearRadius(),
                    build.farGate()));
        }
        out.add("");
        out.add("| Lever | Core % | × DEFAULT | Boxes | Held % | Drift mean | Drift p99 | Drift indoor mean | Error vs REF: mean "
                + "| p99 | indoor mean |");
        out.add("|---|---|---|---|---|---|---|---|---|---|---|");
        for (Run r : runs) {
            double core = r.coreSum / r.bins;
            out.add(String.format(Locale.ROOT, "| %s | %.2f | %.2f | %.1fk | %.0f | %.3f | %.3f | %.3f | %s |", r.lever,
                    core, core / (ref.coreSum / ref.bins), r.boxesSum / r.bins / 1000, r.heldSum / r.bins, r.worstMean,
                    r.worstP99, r.worstIndoor, levers.contains(Lever.REF) ? String.format(Locale.ROOT,
                            "%.3f | %.3f | %.3f", r.errMean, r.errP99, r.errIndoor) : "— | — | —"));
        }
        // M8e: how many cells are fixed walls, and each lever's air at the end (fluid cells: mean, hottest)
        CellGrid3D grid0 = ref.model.region().grid();
        int fixedCells = 0;
        for (int c = 0; c < nx * ny * nz; c++) {
            if (!Double.isNaN(grid0.fixedTemperature(c))) {
                fixedCells++;
            }
        }
        out.add("");
        out.add("**Air at the end** (" + fixedCells + " fixed-wall cells; °C over fluid cells): mean / hottest");
        out.add("");
        byte[] endClasses = AirflowReplayTest.classes(grid0, ref.model.region().background());
        for (Run r : runs) {
            float[] air = r.model.region().thermalState().airArray();
            double sum = 0, max = Double.NEGATIVE_INFINITY;
            int n = 0;
            for (int c = 0; c < air.length; c++) {
                if (endClasses[c] >= 0 && !Float.isNaN(air[c])) {
                    sum += air[c];
                    max = Math.max(max, air[c]);
                    n++;
                }
            }
            out.add(String.format(Locale.ROOT, "- %s: %.2f / %.1f", r.lever, sum / Math.max(1, n), max));
        }
        if (levers.contains(Lever.REF)) {
            out.add("");
            out.add(String.format(Locale.ROOT, "**Time-averaged error against REF** (°C; mean / p99 / indoor mean of |T̄ − "
                    + "T̄_REF| over fluid cells, each run's field averaged once a second): over %d s windows, the worst "
                    + "window; and over the whole summary.", AVERAGE_WINDOW));
            out.add("");
            out.add("| Lever | " + AVERAGE_WINDOW + " s means, worst window | Whole-summary mean |");
            out.add("|---|---|---|");
            for (Run r : runs) {
                out.add(String.format(Locale.ROOT, "| %s | %.3f / %.3f / %.3f | %.3f / %.3f / %.3f |", r.lever, r.avgMean,
                        r.avgP99, r.avgIndoor, r.allMean, r.allP99, r.allIndoor));
            }
            // M8f f1: the far tier's time-averaged error
            out.add("");
            out.add(String.format(Locale.ROOT, "**f1: the far tier's time-averaged error against REF** (°C; cells beyond %.0f "
                    + "blocks of every player and stand-in at each window's end): mean / indoor mean of |T̄ − T̄_REF| over "
                    + "%d s windows, the worst window. TWIN's is the noise floor.", TIER_RADIUS, AVERAGE_WINDOW));
            out.add("");
            out.add("| Lever | Far tier, " + AVERAGE_WINDOW + " s means, worst window: mean / indoor |");
            out.add("|---|---|");
            for (Run r : runs) {
                out.add(String.format(Locale.ROOT, "| %s | %.3f / %.3f |", r.lever, r.avgFarMean, r.avgFarIndoor));
            }
        }
        // M8f f2: over budget
        if (budget != null && levers.stream().anyMatch(AirflowLeverReplayTest::f2)) {
            out.add("");
            out.add("## f2: over budget (M8f, decision 64)");
            out.add("");
            out.add("STALE and SLOW run the 1 °C far tier (FARG10) on a share of FARG10's own step time over the last "
                    + "10 s. STALE steps in lockstep and, over its share, holds the flow for its next step (heat only). "
                    + "SLOW steps only while its share lasts and its clock is a step behind; more than 10 s behind, it "
                    + "drops the backlog. Every table above scores each run as read (its field now). Over the summary: "
                    + "the step time spent as a share of FARG10's; forced holds, % of steps; the clock's lag behind game "
                    + "time and the flow's age as read (since its last full step), s; drops and the seconds dropped.");
            out.add("");
            out.add("| Lever | Share of FARG10: target / spent | Forced holds, % | Clock lag, s: mean / max | Flow age, s: "
                    + "mean / max | Drops (s dropped) |");
            out.add("|---|---|---|---|---|---|");
            for (Run r : runs) {
                out.add(String.format(Locale.ROOT, "| %s | %s / %.2f | %.0f | %.2f / %.2f | %.2f / %.2f | %d (%.0f) |",
                        r.lever, f2(r.lever) ? String.format(Locale.ROOT, "%.2f", share(r.lever)) : "—",
                        budget.tookCounted == 0 ? 0 : (double) r.tookCounted / budget.tookCounted,
                        r.stepsCounted == 0 ? 0 : 100.0 * r.forcedCounted / r.stepsCounted,
                        r.ageSamples == 0 ? 0 : r.lagSum / r.ageSamples, r.lagMax,
                        r.ageSamples == 0 ? 0 : r.ageSum / r.ageSamples, r.ageMax, r.drops, r.droppedSeconds));
            }
        }
        // M8f f0: step time by phase, and the distance split
        out.add("");
        out.add("## f0: step time by phase (M8f)");
        out.add("");
        out.add("Share of each lever's stepping time over the summary, %, from the library's step statistics (heat "
                + "includes its gradients; other is the rest of the mesh step; region is the model's work outside it: "
                + "the exchange and sources). Full and held steps: count and mean wall time, ms.");
        out.add("");
        StringBuilder phaseHead = new StringBuilder("| Lever | Full steps | ms per full step | Held steps | ms per held step |"),
                phaseRule = new StringBuilder("|---|---|---|---|---|");
        for (String p : PHASES) {
            phaseHead.append(" ").append(p).append(" |");
            phaseRule.append("---|");
        }
        out.add(phaseHead.toString());
        out.add(phaseRule.toString());
        for (Run r : runs) {
            double total = (r.fullNanos + r.heldNanos) * 1e-6;
            StringBuilder row = new StringBuilder(String.format(Locale.ROOT, "| %s | %d | %.1f | %d | %.1f |", r.lever,
                    r.fullSteps, r.fullSteps == 0 ? 0 : r.fullNanos * 1e-6 / r.fullSteps, r.heldStepsCounted,
                    r.heldStepsCounted == 0 ? 0 : r.heldNanos * 1e-6 / r.heldStepsCounted));
            for (double v : r.phaseMs) {
                row.append(String.format(Locale.ROOT, " %.1f |", total == 0 ? 0 : 100 * v / total));
            }
            out.add(row.toString());
        }
        out.add("");
        out.add("## f0: by distance from players and stand-ins (M8f, decision 66)");
        out.add("");
        if (!anyBodies) {
            out.add("No player or stand-in was in this region (no body heat recorded): every cell lies beyond every radius.");
            out.add("");
        }
        out.add("Over the summary's bins: the share of air within r of the nearest player or stand-in, and per lever the share "
                + "of boxes whose centre lies beyond r.");
        out.add("");
        StringBuilder shareHead = new StringBuilder("| r, blocks | Air within r, % |"),
                shareRule = new StringBuilder("|---|---|");
        for (Run r : runs) {
            shareHead.append(" ").append(r.lever).append(": boxes beyond r, % |");
            shareRule.append("---|");
        }
        out.add(shareHead.toString());
        out.add(shareRule.toString());
        for (int k = 0; k < RADII.length; k++) {
            StringBuilder row = new StringBuilder(String.format(Locale.ROOT, "| %d | %.1f |", RADII[k],
                    splitBins == 0 ? 0 : withinSum[k] / splitBins));
            for (Run r : runs) {
                row.append(String.format(Locale.ROOT, " %.1f |", r.boxesCounted == 0 ? 0
                        : 100 * r.boxesBeyond[k] / r.boxesCounted));
            }
            out.add(row.toString());
        }
        if (levers.contains(Lever.REF)) {
            out.add("");
            out.add("Error against REF, °C (worst 10 s bin): within r, mean / p99 / indoor mean (the near tier, every metric "
                    + "held); beyond r, mean / indoor mean (the far tier). TWIN's is the noise floor in each tier.");
            out.add("");
            out.add("| Lever | r, blocks | Within r: mean / p99 / indoor | Beyond r: mean / indoor |");
            out.add("|---|---|---|---|");
            for (Run r : runs) {
                if (r.lever == Lever.REF) {
                    continue;
                }
                for (int k = 0; k < RADII.length; k++) {
                    out.add(String.format(Locale.ROOT, "| %s | %d | %.3f / %.3f / %.3f | %.3f / %.3f |", r.lever, RADII[k],
                            r.errNear[k][0], r.errNear[k][1], r.errNear[k][2], r.errFar[k][0], r.errFar[k][2]));
                }
            }
        }
        out.add("");
        out.add("## W0: where velocity counts (DEFAULT)");
        out.add("");
        out.add("Per class (OPEN / NEAR_GROUND / PARTIAL / SHELTERED): the share of its cells where velocity counts under "
                + "the thermal gate (warm boxes and their neighbours), the mean |air − background|, °C, and the share "
                + "more than 0.25 °C from it.");
        out.add("");
        out.add("| Second | Velocity counts, % | Mean departure, °C | Over 0.25 °C, % |");
        out.add("|---|---|---|---|");
        out.addAll(censusRows);
        out.add("");
        out.add("## Per 10 s");
        out.add("");
        StringBuilder head = new StringBuilder("| Second | Weather sent: lattice °C, wind m/s |"),
                rule = new StringBuilder("|---|---|");
        for (Run r : runs) {
            head.append(" ").append(r.lever).append(": core % / boxes / held % / drift mean, p99 |");
            rule.append("---|");
        }
        out.add(head.toString());
        out.add(rule.toString());
        out.addAll(binRows);
        Files.createDirectories(AirflowReplayTest.OUT);
        Files.write(AirflowReplayTest.OUT.resolve(name + ".md"), out);
        System.out.printf(Locale.ROOT, "levers on region %d, %s: %d bins%n", id, variant, binRows.size());
    }

    /** Seconds per window of the time-averaged error. */
    static final int AVERAGE_WINDOW = 30;

    /**
     * M8f f2: one iteration of a STALE or SLOW run at game time {@code game}, s, on its share of FARG10's step time over
     * the last 10 s ({@code budgetTook}: FARG10's step this iteration, ns; {@code budgetWindow}: its steps over the
     * last 10 s, ns; {@code due}: this iteration's events).
     */
    private static void shareStep(Run r, List<Object> due, double game, long budgetTook, long budgetWindow,
            boolean counting) {
        double cap = share(r.lever) * budgetWindow, credit = r.credit + share(r.lever) * budgetTook;
        long spent = 0;
        if (!slow(r.lever)) {
            // STALE: lockstep; over its share, this step holds the flow
            if (!due.isEmpty()) {
                r.model.apply(due);
            }
            if (credit < 0) {
                r.model.region().mesh().holdNextStep();
                if (counting) {
                    r.forcedCounted++;
                }
            }
            spent = r.step(counting);
        } else {
            // SLOW: events wait for its next step; it steps while its share lasts and its clock is a step behind, and
            // past the runtime's cap it drops the backlog (the model unchanged, its clock moved up to game time)
            r.queue.addAll(due);
            double lag = game - r.dropped - r.model.time();
            if (lag > AirflowRuntime.LAG_CAP_SECONDS) {
                r.dropped += lag;
                if (counting) {
                    r.drops++;
                    r.droppedSeconds += lag;
                }
                lag = 0;
            }
            while (lag >= r.model.dt() - 1e-6 && credit - spent >= 0) {
                if (!r.queue.isEmpty()) {
                    r.model.apply(new ArrayList<>(r.queue));
                    r.queue.clear();
                }
                spent += r.step(counting);
                lag = game - r.dropped - r.model.time();
            }
        }
        r.credit = Math.max(-cap, Math.min(cap, credit - spent));
    }

    /** M8f f1: the classes with every cell within the near tier's radius of a body removed (-1). */
    static byte[] farOnly(byte[] classes, double[] bodies, CellGrid3D grid, int nx, int ny, int nz) {
        byte[] far = classes.clone();
        float[] d = distances(bodies, grid, nx, ny, nz);
        for (int c = 0; c < far.length; c++) {
            if (d[c] <= TIER_RADIUS) {
                far[c] = -1;
            }
        }
        return far;
    }

    /** M8f f0: the distance from (x, y, z), region metres, to the nearest body, blocks; +∞ with none. */
    static double nearest(double[] bodies, double x, double y, double z) {
        double best = Double.POSITIVE_INFINITY;
        if (bodies != null) {
            for (int i = 0; i + 3 < bodies.length; i += 4) {
                double dx = x - bodies[i], dy = y - bodies[i + 1], dz = z - bodies[i + 2];
                best = Math.min(best, dx * dx + dy * dy + dz * dz);
            }
        }
        return Math.sqrt(best);
    }

    /** M8f f0: each cell's distance (from its centre) to the nearest body, blocks; +∞ with none. */
    static float[] distances(double[] bodies, CellGrid3D grid, int nx, int ny, int nz) {
        float[] d = new float[nx * ny * nz];
        for (int y = 0; y < ny; y++) {
            for (int z = 0; z < nz; z++) {
                for (int x = 0; x < nx; x++) {
                    d[grid.index(x, y, z)] = (float) nearest(bodies, x + 0.5, y + 0.5, z + 0.5);
                }
            }
        }
        return d;
    }

    /** M8c c4: a weather send as a row reports it: the lattice's lowest and highest point, °C, and the wind, m/s. */
    private static double[] weatherOf(float[] lattice, double windX, double windZ) {
        double lo = Double.NaN, hi = Double.NaN;
        if (lattice != null) {
            lo = Double.POSITIVE_INFINITY;
            hi = Double.NEGATIVE_INFINITY;
            for (float v : lattice) {
                lo = Math.min(lo, v);
                hi = Math.max(hi, v);
            }
        }
        return new double[] {lo, hi, Math.hypot(windX, windZ)};
    }

    /**
     * Scores each run's time-averaged field against REF's: the current window's (keeping the worst, then clearing it),
     * or, when {@code whole}, the whole summary's (a partial last window counts if it has at least half a window). M8f
     * f1: a window also scores the far tier's cells ({@code farClasses}; null skips it).
     */
    private static void averageError(List<Run> runs, byte[] classes, byte[] farClasses, boolean whole) {
        Run truth = runs.stream().filter(x -> x.lever == Lever.REF).findFirst().orElse(null);
        if (truth == null || truth.sumWindow == null) {
            return;
        }
        boolean windowCounts = truth.samplesWindow >= (whole ? AVERAGE_WINDOW / 2 : AVERAGE_WINDOW);
        float[] t = mean(truth.sumWindow, truth.samplesWindow), all = mean(truth.sumAll, truth.samplesAll);
        for (Run r : runs) {
            if (windowCounts && r.samplesWindow > 0) {
                float[] avg = mean(r.sumWindow, r.samplesWindow);
                double[] e = drift(t, avg, classes);
                r.avgMean = Math.max(r.avgMean, e[0]);
                r.avgP99 = Math.max(r.avgP99, e[1]);
                r.avgIndoor = Math.max(r.avgIndoor, e[2]);
                if (farClasses != null) {
                    double[] f = drift(t, avg, farClasses);
                    r.avgFarMean = Math.max(r.avgFarMean, f[0]);
                    r.avgFarIndoor = Math.max(r.avgFarIndoor, f[2]);
                }
            }
            java.util.Arrays.fill(r.sumWindow, 0);
            r.samplesWindow = 0;
            if (whole && r.samplesAll > 0) {
                double[] e = drift(all, mean(r.sumAll, r.samplesAll), classes);
                r.allMean = e[0];
                r.allP99 = e[1];
                r.allIndoor = e[2];
            }
        }
    }

    private static float[] mean(double[] sum, int n) {
        float[] m = new float[sum.length];
        for (int c = 0; c < sum.length; c++) {
            m[c] = (float) (sum[c] / Math.max(1, n));
        }
        return m;
    }

    /** One W0 row: per class, % of cells where velocity counts, mean |air − background| and % over 0.25 °C. */
    private static String census(double second, AirflowRegionModel model, byte[] classes, float[] air) {
        AdaptiveMesh3D mesh = model.region().mesh();
        Background3D bg = model.region().background();
        int[] cells = new int[4], counts = new int[4], over = new int[4];
        double[] departure = new double[4];
        for (int c = 0; c < classes.length; c++) {
            byte k = classes[c];
            if (k < 0) {
                continue;
            }
            cells[k]++;
            if (mesh.velocityCounts(c)) {
                counts[k]++;
            }
            double d = Math.abs(air[c] - bg.cell(c));
            departure[k] += d;
            if (d > 0.25) {
                over[k]++;
            }
        }
        StringBuilder a = new StringBuilder(), b = new StringBuilder(), o = new StringBuilder();
        for (int k = 0; k < 4; k++) {
            String sep = k == 0 ? "" : " / ";
            a.append(sep).append(pct(counts[k], cells[k]));
            b.append(sep).append(cells[k] == 0 ? "—" : String.format(Locale.ROOT, "%.2f", departure[k] / cells[k]));
            o.append(sep).append(pct(over[k], cells[k]));
        }
        return String.format(Locale.ROOT, "| %.0f | %s | %s | %s |", second, a, b, o);
    }

    private static String pct(int n, int of) {
        return of == 0 ? "—" : String.format(Locale.ROOT, "%.0f", 100.0 * n / of);
    }

    /** Over fluid cells: mean and 99th percentile of |ΔT|, and the mean over PARTIAL and SHELTERED cells. */
    static double[] drift(float[] ref, float[] other, byte[] classes) {
        double[] d = new double[classes.length];
        int n = 0, indoorN = 0;
        double sum = 0, indoor = 0;
        for (int c = 0; c < classes.length; c++) {
            if (classes[c] < 0) {
                continue;
            }
            double x = Math.abs(ref[c] - other[c]);
            if (Double.isNaN(x)) {
                continue; // a cell solid for part of a time average (edits)
            }
            d[n++] = x;
            sum += x;
            if (classes[c] >= 2) {
                indoor += x;
                indoorN++;
            }
        }
        if (n == 0) {
            return new double[3];
        }
        double[] sorted = Arrays.copyOf(d, n);
        Arrays.sort(sorted);
        return new double[] {sum / n, sorted[Math.min(n - 1, (int) Math.ceil(0.99 * n) - 1)],
                indoorN == 0 ? 0 : indoor / indoorN};
    }
}
