// Written by Claude (M9b).
// Edited by Claude: S2 asserts the engine room's ordering, not flow through its lone hatch (M9b, decision 16).
// Edited by Claude: test ships held level and still; the hangar roof built once the ship has bounds; diagnostics in the
// report (M9b follow-up).
// Edited by Claude: the readers aboard read the ship's region (M9c).
// Edited by Claude: a ship's air saved in its plot chunks: reloaded, flown away and back, reassembled (M9d).
// Edited by Claude: S4 cut into tiles, its border against the uncut hull, and merged under LINKED (M9d).
// Edited by Claude: Bright's must-work scenarios: a cabin warm in flight, a hold cool for food, a hangar's shelter, a
// house assembled into a ship opening fresh (M9e).
// Edited by Claude: the ship recordings for the lever replays, behind -Pmeteodyne.shipRecord; scenario 7, an engine
// room warming the cabin through an open doorway (M9e, decision 19).
// Ported by Claude: lava aboard heats the air over it, from HeatShipGameTests (M9f).
// Edited by Claude: the doorway's ships held loaded; an autosave mid-run; the flight read over the air its region was
// restored over (M9f f3).
package dev.brights0ng.meteodyne.sable.gametest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import dev.brights0ng.meteodyne.Meteodyne;
import dev.brights0ng.meteodyne.airflow.AirflowMerge;
import dev.brights0ng.meteodyne.airflow.AirflowRuntime;
import dev.brights0ng.meteodyne.airflow.AirflowShipRegions;
import dev.brights0ng.meteodyne.airflow.AirflowShipRun;
import dev.brights0ng.meteodyne.airflow.AirflowTemperatures;
import dev.brights0ng.meteodyne.climate.MeteodyneTemperature;
import dev.brights0ng.meteodyne.climate.PersonClimate;
import dev.brights0ng.meteodyne.climate.Temperature;
import dev.brights0ng.meteodyne.instrument.InstrumentReadings;
import dev.brights0ng.meteodyne.sable.gametest.ShipScenes.Box;
import dev.brights0ng.meteodyne.sable.gametest.ShipScenes.Kind;
import dev.brights0ng.meteodyne.sable.gametest.ShipScenes.Room;
import dev.brights0ng.meteodyne.sable.gametest.ShipScenes.Scene;
import dev.brights0ng.meteodyne.wind.WindSources;
import dev.brights0ng.paradynelib.gametest.GameTestStructures;
import dev.brights0ng.paradynelib.wind.WindColumn;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelData;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelSerializer;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * GreedyFluids M9b: the test ships ({@link ShipScenes}) under AIRFLOW, each ship one region in its plot
 * ({@link AirflowShipRegions}). Part b's gate.
 * <ul>
 *   <li>Always on: S1–S3, each about a minute of game time. The live region runs on the air thread; the orderings are
 *       read from a copy of it built from the same spec and stepped here for {@link #CHECK_SECONDS} (its energy
 *       budget step by step, and AirflowPlausibility's band on every step). S1: room A warms, room B (shut door) stays
 *       below it, the deck reads the background; an edit is posted and one that changes the OUTSIDE set rebuilds the
 *       region. S2 at 12 m/s: the region takes the cap, 8.0 m/s, and the engine room ends cooler than moored (the
 *       wind's exchange at the open hatch; decision 16). S3: the hold stays below room A. And the lifecycle: a region retires after its grace
 *       with nobody near, and at once when its ship is removed.</li>
 *   <li>Report-only, with {@code -Pmeteodyne.shipScenes}: 10 minutes of each scene in each flight state, written to
 *       {@code airflow-<scene>-<state>.json} in {@code build/m9b} beside M9a's {@code build/m9a}.</li>
 * </ul>
 * Needs Sable: registered by {@code MeteodyneSable} only when Sable is loaded.
 */
@PrefixGameTestTemplate(false)
public final class AirflowShipSceneGameTests {

    private static final String SCRATCH = GameTestStructures.EMPTY;
    private static final String TEMPLATE = Meteodyne.MODID + ":" + GameTestStructures.EMPTY;
    /** Game time the always-on checks step, s. */
    private static final double CHECK_SECONDS = 60;
    /** Game time each report state runs, s (10 minutes, as M9a's LEGACY). */
    private static final double SECONDS = 600;
    /** The turn: 12 m/s swung 90 degrees over this many seconds, in one-second steps (as M9a's). */
    private static final int TURN_SECONDS = 10;
    /** The most the energy budget may miss by over a run, relative to its gross terms. */
    private static final double RESIDUAL = 1e-3;

    enum State {
        MOORED("moored", 0),
        CRUISE4("cruise4", 4),
        CRUISE12("cruise12", 12),
        TURNING("turning", 12),
        HANGAR("hangar", 12);

        final String id;
        final double speed;

        State(String id, double speed) {
            this.id = id;
            this.speed = speed;
        }
    }

    // ---- helpers ----

    /** A scene under AIRFLOW, its region kept open, until {@link #close}. */
    private record Live(Scene scene, AirflowShipRun.Session session, WindColumn windBefore, Vector3d at) {
        ServerSubLevel ship() {
            return scene.ship();
        }

        AirflowShipRegions ships() {
            return session.ships();
        }

        AirflowShipRegions.Region region() {
            return ships().regionOf(ship());
        }
    }

    private static Live open(GameTestHelper helper, Kind kind, double windX, double windZ) {
        WindColumn before = WindSources.override();
        WindSources.setOverride(WindColumn.uniform(windX, windZ));
        AirflowShipRun.Session session = AirflowShipRun.start(helper.getLevel());
        Scene scene = ShipScenes.build(helper, kind);
        session.ships().keepForTests(scene.ship(), true);
        return new Live(scene, session, before, new Vector3d(scene.ship().logicalPose().position()));
    }

    /**
     * Holds a ship where it was spawned, level and still. A test ship has nothing holding it up: over the ticks a
     * live region takes to build, Sable drops it and it may tumble, which turns and slows the wind against it (S3 at
     * 12 m/s read 3.6 m/s, rolled 32 degrees). M9a's LEGACY runs read everything in the tick they were built in.
     */
    private static void hold(GameTestHelper helper, ServerSubLevel ship, Vector3dc at) {
        if (ship.isRemoved()) {
            return;
        }
        SubLevelPhysicsSystem physics = SubLevelContainer.getContainer(helper.getLevel()).physicsSystem();
        physics.getPipeline().resetVelocity(ship);
        physics.getPhysicsHandle(ship).teleport(at, new Quaterniond());
    }

    private static void close(GameTestHelper helper, Live l) {
        l.ships().keepForTests(l.ship(), false);
        ShipScenes.remove(helper, l.ship());
        l.session().stop();
        WindSources.setOverride(l.windBefore());
    }

    /** Whether the ship's region is built and has stepped. */
    private static boolean running(AirflowShipRegions.Region r) {
        return r != null && r.slot() != null && r.slot().status() == AirflowRuntime.Status.RUNNING
                && r.slot().steps() >= 2 && !r.rebuilding();
    }

    /** Runs {@code body} once the scene's region runs, then cleans up and succeeds (or fails, cleaning up). */
    private static void whenRunning(GameTestHelper helper, Live l, Consumer<AirflowShipRegions.Region> body) {
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                close(helper, l);
            }
        };
        helper.onEachTick(() -> {
            if (!done[0]) {
                hold(helper, l.ship(), l.at());
            }
            if (!done[0] && helper.getTick() >= 1990) {
                cleanup.run(); // about to time out: leave nothing running
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(running(l.region()),
                        "waiting for the ship's region to run: " + l.region()))
                .thenExecute(() -> {
                    try {
                        body.accept(l.region());
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /** The plot block at a scene position. */
    private static BlockPos at(Live l, int x, int y, int z) {
        return ShipScenes.plot(l.ship(), x, y, z);
    }

    /** A room's mean offset over its air cells, C. */
    private static double mean(AirflowShipRun run, ServerSubLevel ship, Box in) {
        double sum = 0;
        int n = 0;
        for (int y = in.y0(); y <= in.y1(); y++) {
            for (int z = in.z0(); z <= in.z1(); z++) {
                for (int x = in.x0(); x <= in.x1(); x++) {
                    if (ShipScenes.isAir(ship, x, y, z)) {
                        sum += run.t(ShipScenes.plot(ship, x, y, z)) - run.background();
                        n++;
                    }
                }
            }
        }
        return n == 0 ? Double.NaN : sum / n;
    }

    private static Box room(Scene s, String name) {
        for (Room r : s.rooms()) {
            if (r.name().equals(name)) {
                return r.inside();
            }
        }
        throw new IllegalArgumentException(name);
    }

    /** The energy budget and the live region's health. */
    private static void sound(GameTestHelper helper, String what, AirflowShipRegions.Region r, AirflowShipRun... runs) {
        for (AirflowShipRun run : runs) {
            helper.assertTrue(run.residual() <= RESIDUAL, what + ": the energy budget closes within " + RESIDUAL
                    + ": " + run.residual() + " (terms " + java.util.Arrays.toString(run.budget()) + ")");
            helper.assertTrue(run.desyncs() == 0, what + ": no desyncs in the copy");
        }
        AirflowRuntime.Slot slot = r.slot();
        helper.assertTrue(slot.failures() == 0 && slot.status() == AirflowRuntime.Status.RUNNING,
                what + ": the live region never failed: " + slot.failure());
        helper.assertTrue(slot.counters().desyncs() == 0, what + ": no desyncs live: " + slot.counters());
    }

    // ---- always on ----

    /** S1 moored: room A warms, room B below it, the deck reads the background; edits posted, and rebuilt. */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_s1", timeoutTicks = 2000)
    public static void s1AirflowWarmsRoomAAboveRoomBAndTheDeckIsOutside(GameTestHelper helper) {
        Live l = open(helper, Kind.S1_CABIN, 0, 0);
        int[] edits = new int[2];
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                close(helper, l);
            }
        };
        helper.onEachTick(() -> {
            if (!done[0]) {
                hold(helper, l.ship(), l.at());
            }
            if (!done[0] && helper.getTick() >= 1990) {
                cleanup.run();
            }
        });
        BlockState roof = ShipScenes.get(l.ship(), -3, 4, 0);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(running(l.region()), "waiting for S1's region"))
                .thenExecute(() -> {
                    AirflowShipRegions.Region r = l.region();
                    AirflowShipRun run = AirflowShipRun.of(r, r.sentWindX(), r.sentWindZ()).until(CHECK_SECONDS);
                    double a = mean(run, l.ship(), room(l.scene(), "roomA"));
                    double b = mean(run, l.ship(), room(l.scene(), "roomB"));
                    BlockPos deck = at(l, 0, 2, 4);
                    helper.assertTrue(run.outside(deck), "s1: the deck air is OUTSIDE");
                    helper.assertTrue(!run.outside(at(l, -3, 2, 0)), "s1: room A is simulated");
                    helper.assertTrue(a > 0.5, "s1: room A warms: " + a);
                    helper.assertTrue(b < a, "s1: room B (shut door) stays below room A: " + b + " vs " + a);
                    double d = run.t(deck) - run.background();
                    helper.assertTrue(Math.abs(d) < 0.05, "s1: the deck reads the background: " + d);
                    sound(helper, "s1", r, run);
                    Meteodyne.LOGGER.info("M9b AIRFLOW s1 check {} s: roomA {} roomB {} deck {} | box {} | {} boxes,"
                                    + " {} ms/step, residual {}", CHECK_SECONDS, fmt(a), fmt(b), fmt(d),
                            java.util.Arrays.toString(r.box()), run.boxes(), fmt(run.stepMs()), run.residual());
                    // An edit inside room B leaves the OUTSIDE set alone: posted
                    edits[0] = (int) r.slot().counters().edits();
                    ShipScenes.set(l.ship(), 3, 1, 0, Blocks.OAK_PLANKS.defaultBlockState());
                })
                .thenWaitUntil(() -> {
                    AirflowShipRegions.Region r = l.region();
                    helper.assertTrue(r.slot().counters().edits() > edits[0], "waiting for the edit to be posted");
                    helper.assertTrue(r.rebuilds() == 0, "s1: an edit inside a room is posted, not rebuilt");
                })
                .thenExecute(() -> {
                    // A hole in room A's roof opens it to the sky: the OUTSIDE set changes and the region is rebuilt
                    edits[1] = l.region().rebuilds();
                    ShipScenes.set(l.ship(), -3, 4, 0, Blocks.AIR.defaultBlockState());
                })
                .thenWaitUntil(() -> {
                    AirflowShipRegions.Region r = l.region();
                    helper.assertTrue(r.rebuilds() > edits[1] && running(r),
                            "waiting for the region to be rebuilt from its save");
                })
                .thenExecute(() -> {
                    AirflowShipRegions.Region r = l.region();
                    AirflowShipRun run = AirflowShipRun.of(r, 0, 0);
                    helper.assertTrue(run.outside(at(l, -3, 4, 0)), "s1: the roof hole is OUTSIDE");
                    helper.assertTrue(mean(run, l.ship(), room(l.scene(), "roomA")) > 0.25,
                            "s1: the rebuilt region kept room A's heat");
                    sound(helper, "s1 rebuilt", r, run.until(5));
                    ShipScenes.set(l.ship(), -3, 4, 0, roof);
                    cleanup.run();
                })
                .thenSucceed();
    }

    /** S2 at 12 m/s: the region takes 8.0, and its engine room ends cooler than moored (the hatch's exchange). */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_s2", timeoutTicks = 2000)
    public static void s2AirflowTakesTheCappedWindThroughTheHatch(GameTestHelper helper) {
        Live l = open(helper, Kind.S2_ENGINE, 12, 0);
        whenRunning(helper, l, r -> {
            double speed = Math.hypot(r.sentWindX(), r.sentWindZ());
            helper.assertTrue(Math.abs(speed - 8.0) < 1e-6, "s2: 12 m/s is capped to 8.0: " + speed);
            AirflowShipRun windy = AirflowShipRun.of(r, r.sentWindX(), r.sentWindZ()).until(CHECK_SECONDS);
            AirflowShipRun moored = AirflowShipRun.of(r, 0, 0).until(CHECK_SECONDS);
            Box engine = room(l.scene(), "engine");
            double w = mean(windy, l.ship(), engine), m = mean(moored, l.ship(), engine);
            double hatch = windy.speed(at(l, -3, 4, 0)), still = moored.speed(at(l, -3, 4, 0));
            double cabin = mean(windy, l.ship(), room(l.scene(), "cabin"));
            Meteodyne.LOGGER.info("M9b AIRFLOW s2 check {} s: engine {} (moored {}) cabin {} hatch {} m/s (moored {},"
                            + " below it {}) | box {} | {} boxes, {} ms/step, residual {}", CHECK_SECONDS, fmt(w),
                    fmt(m), fmt(cabin), hatch, still, windy.speed(at(l, -3, 3, 0)), java.util.Arrays.toString(r.box()),
                    windy.boxes(), fmt(windy.stepMs()), windy.residual());
            // No assert on the air through the hatch: one cell face carries one normal velocity, so a lone opening
            // passes no net flow (it reads about 3e-6 m/s). The wind reaches the room as the opening's heat exchange
            // with the background (GreedyFluids 7ecf20b, decision 16), which the engine room's ordering below reads.
            helper.assertTrue(w < m, "s2: the engine room ends cooler at 12 m/s than moored: " + w + " vs " + m);
            sound(helper, "s2", r, windy, moored);
        });
    }

    /** S3 moored: the hold stays below room A. */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_s3", timeoutTicks = 2000)
    public static void s3AirflowKeepsTheHoldBelowRoomA(GameTestHelper helper) {
        Live l = open(helper, Kind.S3_HOLD, 0, 0);
        whenRunning(helper, l, r -> {
            AirflowShipRun run = AirflowShipRun.of(r, r.sentWindX(), r.sentWindZ()).until(CHECK_SECONDS);
            double a = mean(run, l.ship(), room(l.scene(), "roomA"));
            double hold = mean(run, l.ship(), room(l.scene(), "hold"));
            helper.assertTrue(hold < a, "s3: the hold stays below room A: " + hold + " vs " + a);
            // M9e (decision 8): cool enough for food: near the outside air while room A above it is warm
            helper.assertTrue(a > WARM_ROOM && Math.abs(hold) < HOLD_NEAR, "s3: the hold stays within " + HOLD_NEAR
                    + " C of the outside air (" + hold + ") while room A is warm (" + a + ")");
            helper.assertTrue(!run.outside(at(l, -3, -2, 0)), "s3: the hold is simulated");
            sound(helper, "s3", r, run);
            Meteodyne.LOGGER.info("M9b AIRFLOW s3 check {} s: roomA {} hold {} | box {} | {} boxes, {} ms/step,"
                            + " residual {}", CHECK_SECONDS, fmt(a), fmt(hold), java.util.Arrays.toString(r.box()),
                    run.boxes(), fmt(run.stepMs()), run.residual());
        });
    }

    // ---- the readers (M9c) ----

    /** How far a reader aboard may read from the frame at its point, C (the readers' outside air is not the ship's). */
    private static final double READER_TOLERANCE = 0.5;
    /** How warm room A's air must be over the ship's outside air before the readers are read, C. */
    private static final double WARM = 0.5;

    /** The live frame's air at a plot point, C (LIVE), or NaN. */
    private static double frame(ServerLevel level, Vec3 plot) {
        AirflowTemperatures.Reading r = AirflowTemperatures.at(level, plot.x, plot.y, plot.z);
        return r != null && r.source() == AirflowTemperatures.Source.LIVE ? r.celsius() : Double.NaN;
    }

    /** One row of the reader table, logged: frame air, the reader's reading, the difference. */
    private static void row(String reader, double frame, double reading) {
        Meteodyne.LOGGER.info("M9c reader {}: frame {} reading {} difference {}", reader, fmt(frame), fmt(reading),
                fmt(reading - frame));
    }

    /** Runs {@code body} once the region runs and room A (scene block {@code warm}) is {@link #WARM} over outside. */
    private static void whenWarm(GameTestHelper helper, Live l, BlockPos warm, Consumer<AirflowShipRegions.Region> body) {
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                close(helper, l);
            }
        };
        helper.onEachTick(() -> {
            if (!done[0]) {
                hold(helper, l.ship(), l.at());
            }
            if (!done[0] && helper.getTick() >= 1990) {
                cleanup.run();
            }
        });
        Vec3 p = Vec3.atCenterOf(at(l, warm.getX(), warm.getY(), warm.getZ()));
        helper.startSequence()
                .thenWaitUntil(() -> {
                    AirflowShipRegions.Region r = l.region();
                    helper.assertTrue(running(r), "waiting for the ship's region to run");
                    double f = frame(helper.getLevel(), p);
                    helper.assertTrue(f - r.outsideT() > WARM, "waiting for room A to warm: " + f + " over "
                            + r.outsideT());
                })
                .thenExecute(() -> {
                    try {
                        body.accept(l.region());
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /**
     * S1 moored: a thermometer in room A, a person standing in it (their body in the world, carried into the plot)
     * read the ship's air; one on the deck reads the background, and none outside the ship reads the ship's frame.
     */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_readers_s1",
            timeoutTicks = 2000)
    public static void s1ReadersAboardReadTheShipsAirAndTheDeckReadsTheBackground(GameTestHelper helper) {
        Live l = open(helper, Kind.S1_CABIN, 0, 0);
        ServerLevel level = helper.getLevel();
        whenWarm(helper, l, new BlockPos(-3, 2, 0), r -> {
            double outside = r.outsideT();
            // A thermometer mounted in room A (stored in the plot)
            Vec3 thermo = Vec3.atCenterOf(at(l, -3, 2, 0));
            double f = frame(level, thermo), t = InstrumentReadings.temperature(level, thermo);
            row("s1 thermometer room A", f, t);
            helper.assertTrue(f - outside > WARM, "s1: room A is warm: " + f + " over " + outside);
            helper.assertTrue(Math.abs(t - f) < READER_TOLERANCE, "s1: the thermometer reads the frame: " + t
                    + " vs " + f);

            // A person in room A: their body in the world, carried into the plot
            Vec3 feet = InstrumentReadings.worldPoint(level, Vec3.atCenterOf(at(l, -3, 1, 0))).add(0, -0.5, 0);
            Player person = helper.makeMockPlayer(GameType.SURVIVAL);
            person.setPos(feet);
            PersonClimate.Sample felt = PersonClimate.sample(level, person);
            Vec3 body = Vec3.atCenterOf(at(l, -3, 1, 0)).add(0, -0.5 + 0.9, 0);
            double fb = frame(level, body);
            double air = Temperature.at(level, BlockPos.containing(feet.add(0, 0.9, 0)));
            row("s1 person room A", fb, air + felt.roomC());
            helper.assertTrue(felt.roomC() > WARM, "s1: the person feels room A's warmth: " + felt.roomC());
            helper.assertTrue(Math.abs(air + felt.roomC() - fb) < READER_TOLERANCE,
                    "s1: the person reads the frame: " + (air + felt.roomC()) + " vs " + fb);

            // On the deck (OUTSIDE): the background, in the plot and held in the world
            Vec3 deck = Vec3.atCenterOf(at(l, 0, 2, 4));
            AirflowTemperatures.Reading dr = AirflowTemperatures.at(level, deck.x, deck.y, deck.z);
            helper.assertTrue(dr.source() == AirflowTemperatures.Source.BACKGROUND,
                    "s1: the deck reads the background: " + dr);
            double deckAir = MeteodyneTemperature.INSTANCE.air(level, BlockPos.containing(deck));
            double deckT = InstrumentReadings.temperature(level, deck);
            row("s1 thermometer deck", deckAir, deckT);
            helper.assertTrue(deckT == deckAir, "s1: the deck's thermometer reads the outside air: " + deckT + " vs "
                    + deckAir);
            Vec3 deckWorld = InstrumentReadings.worldPoint(level, deck);
            Player onDeckPerson = helper.makeMockPlayer(GameType.SURVIVAL); // a sample is cached per person
            onDeckPerson.setPos(deckWorld.add(0, -0.9, 0));
            PersonClimate.Sample onDeck = PersonClimate.sample(level, onDeckPerson);
            row("s1 person deck", 0, onDeck.roomC());
            helper.assertTrue(onDeck.roomC() == 0, "s1: on the deck a person feels no room: " + onDeck.roomC());

            // Beside the ship, out of its bounds: nothing of its frame
            Vec3 beside = InstrumentReadings.worldPoint(level, thermo).add(0, 0, 20);
            double room = MeteodyneTemperature.INSTANCE.room(level, beside);
            Player besidePerson = helper.makeMockPlayer(GameType.SURVIVAL);
            besidePerson.setPos(beside.add(0, -0.9, 0));
            PersonClimate.Sample out = PersonClimate.sample(level, besidePerson);
            row("s1 beside the ship", 0, room);
            helper.assertTrue(room == 0 && out.roomC() == 0, "s1: beside the ship no reader reads its frame: " + room
                    + ", " + out.roomC());
            Meteodyne.LOGGER.info("M9c readers s1: outside {} (Temperature.at at the ship's world centre)",
                    fmt(outside));

            // The debug view sends the ship's frame in its plot, for the client to draw through the ship's pose
            int[] box = r.box();
            int cells = 0;
            boolean found = false;
            for (dev.brights0ng.meteodyne.airflow.AirflowView.Payload v : l.session().view()) {
                if (v.id() == -r.id()) {
                    found = true;
                    helper.assertTrue(v.ox() == box[0] && v.oy() == box[1] && v.oz() == box[2] && v.sx() == box[3],
                            "s1: the view sends the region's own box in the plot");
                    helper.assertTrue((v.state() & ~dev.brights0ng.meteodyne.airflow.AirflowView.EMPTY)
                            == dev.brights0ng.meteodyne.airflow.AirflowView.RUNNING, "s1: drawn as running");
                    cells += v.count();
                }
            }
            helper.assertTrue(found && cells > 0, "s1: the view sends the ship's warm air: " + cells + " cells");
            Meteodyne.LOGGER.info("M9c view s1: {} cells sent", cells);
        });
    }

    /**
     * S1 moored: a stand-in in room B (shut door, no source) is sent to the live region as a body, and a body there
     * warms room B over the same minute without one (copies of the live region, as the always-on checks).
     */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_bodies",
            timeoutTicks = 2000)
    public static void s1ABodyAboardWarmsItsRoom(GameTestHelper helper) {
        Live l = open(helper, Kind.S1_CABIN, 0, 0);
        ServerLevel level = helper.getLevel();
        Vec3 feet = InstrumentReadings.worldPoint(level, Vec3.atCenterOf(at(l, 3, 1, 0))).add(0, -0.5, 0);
        l.session().standIn("m9c-body", feet);
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                l.session().removeStandIn("m9c-body");
                close(helper, l);
            }
        };
        helper.onEachTick(() -> {
            if (!done[0]) {
                hold(helper, l.ship(), l.at());
            }
            if (!done[0] && helper.getTick() >= 1990) {
                cleanup.run();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> {
                    AirflowShipRegions.Region r = l.region();
                    helper.assertTrue(running(r), "waiting for S1's region");
                    helper.assertTrue(r.bodiesSent() == 1, "waiting for the stand-in aboard to be sent as a body");
                })
                .thenExecute(() -> {
                    try {
                        AirflowShipRegions.Region r = l.region();
                        // The world's tiles leave it out (neither its heat nor an anchor): it is in the ship's air
                        helper.assertTrue(!l.session().inWorld(feet),
                                "s1: a body aboard is not the world tiles' body");
                        helper.assertTrue(l.session().inWorld(feet.add(0, 0, 20)),
                                "s1: a body beside the ship is the world tiles'");
                        Vec3 middle = Vec3.atCenterOf(at(l, 3, 1, 0)).add(0, 0.4, 0);
                        AirflowShipRun with = AirflowShipRun.of(r, 0, 0).bodies(List.of(middle)).until(CHECK_SECONDS);
                        AirflowShipRun without = AirflowShipRun.of(r, 0, 0).until(CHECK_SECONDS);
                        Box b = room(l.scene(), "roomB");
                        double w = mean(with, l.ship(), b), n = mean(without, l.ship(), b);
                        Meteodyne.LOGGER.info("M9c body s1 room B over {} s: with a body {} without {}", CHECK_SECONDS,
                                fmt(w), fmt(n));
                        helper.assertTrue(w > n + 0.1, "s1: a body aboard warms room B: " + w + " vs " + n);
                        sound(helper, "s1 body", r, with, without);
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /** S3 moored: food in a chest in the hold reads the hold's air. */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_readers_s3",
            timeoutTicks = 2000)
    public static void s3FoodInTheHoldReadsTheHoldsAir(GameTestHelper helper) {
        Live l = open(helper, Kind.S3_HOLD, 0, 0);
        ServerLevel level = helper.getLevel();
        whenWarm(helper, l, new BlockPos(-3, 2, 0), r -> {
            // FoodTemperature's sum: the provider's air at the chest's block, its room at the block's centre
            BlockPos chest = at(l, ShipScenes.S3_CHEST.getX(), ShipScenes.S3_CHEST.getY(), ShipScenes.S3_CHEST.getZ());
            Vec3 c = Vec3.atCenterOf(chest);
            double f = frame(level, c);
            double food = MeteodyneTemperature.INSTANCE.air(level, chest) + MeteodyneTemperature.INSTANCE.room(level, c);
            row("s3 food in the hold", f, food);
            helper.assertTrue(!Double.isNaN(f), "s3: the chest reads the hold's live air");
            helper.assertTrue(Math.abs(food - f) < READER_TOLERANCE, "s3: the food reads the frame: " + food + " vs "
                    + f);
            double a = frame(level, Vec3.atCenterOf(at(l, -3, 2, 0)));
            helper.assertTrue(food < a, "s3: the hold is cooler than room A: " + food + " vs " + a);
        });
    }

    // ---- saves (M9d) ----

    /** Room A's middle in S1. */
    private static final BlockPos ROOM_A = new BlockPos(-3, 2, 0);
    /** How warm room A must be before it is saved, C over the outside air. */
    private static final double SAVED_WARM = 5;

    /** Room A's live offset over the ship's outside air, C, or NaN. */
    private static double liveA(ServerLevel level, ServerSubLevel ship, AirflowShipRegions.Region r) {
        return r == null ? Double.NaN : frame(level, Vec3.atCenterOf(ShipScenes.plot(ship, -3, 2, 0))) - r.outsideT();
    }

    /** Holds the ships in {@code ships[0]} at {@code at} every tick until {@code done[0]}; cleans up near the timeout. */
    private static void holding(GameTestHelper helper, ServerSubLevel[] ships, Vector3d at, boolean[] done,
                                Runnable cleanup, int timeout) {
        helper.onEachTick(() -> {
            if (!done[0] && ships[0] != null) {
                hold(helper, ships[0], at);
            }
            if (!done[0] && helper.getTick() >= timeout - 10) {
                cleanup.run();
            }
        });
    }

    /**
     * S1's warm cabin survives an unload and reload of its ship (Sable's own serializer: its plot and chunks to a tag
     * and back, as a save and a later load do; a whole server restart can't run inside a game test): the save is in
     * the reloaded plot chunk, and the new region is built from it, room A still warm.
     */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_save_reload",
            timeoutTicks = 2000)
    public static void s1WarmCabinSurvivesAnUnloadAndReload(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Live l = open(helper, Kind.S1_CABIN, 0, 0);
        ServerSubLevel[] ship = {l.ship()};
        BlockPos a = at(l, ROOM_A.getX(), ROOM_A.getY(), ROOM_A.getZ());
        double[] before = new double[3];
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                l.ships().keepForTests(ship[0], false);
                if (!ship[0].isRemoved()) {
                    ShipScenes.remove(helper, ship[0]);
                }
                l.session().stop();
                WindSources.setOverride(l.windBefore());
            }
        };
        holding(helper, ship, l.at(), done, cleanup, 2000);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    AirflowShipRegions.Region r = l.ships().regionOf(ship[0]);
                    helper.assertTrue(running(r), "waiting for S1's region");
                    helper.assertTrue(liveA(level, ship[0], r) > SAVED_WARM, "waiting for room A to warm");
                })
                .thenExecute(() -> l.ships().regionOf(ship[0]).slot().requestSave())
                .thenWaitUntil(() -> helper.assertTrue(!Double.isNaN(AirflowShipRun.saved(level, a)),
                        "waiting for the save to be written into the plot chunk"))
                .thenExecute(() -> {
                    before[0] = liveA(level, ship[0], l.ships().regionOf(ship[0]));
                    before[1] = AirflowShipRun.saved(level, a);
                    // Unloaded (not removed: its saves stay), then loaded again from what Sable wrote
                    ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
                    SubLevelData data = SubLevelSerializer.toData(ship[0], List.of());
                    l.ships().keepForTests(ship[0], false);
                    container.removeSubLevel(ship[0], SubLevelRemovalReason.UNLOADED);
                    ServerSubLevel back = SubLevelSerializer.fullyLoad(level,
                            SubLevelSerializer.fromData(data.fullTag()));
                    helper.assertTrue(back != null, "s1: the ship loads again");
                    ship[0] = back;
                    l.ships().keepForTests(back, true);
                    before[2] = AirflowShipRun.saved(level, a);
                    helper.assertTrue(!Double.isNaN(before[2]), "s1: the reloaded plot chunk holds the save");
                })
                .thenWaitUntil(() -> helper.assertTrue(running(l.ships().regionOf(ship[0])),
                        "waiting for the reloaded ship's region"))
                .thenExecute(() -> {
                    AirflowShipRegions.Region r = l.ships().regionOf(ship[0]);
                    double after = liveA(level, ship[0], r);
                    Meteodyne.LOGGER.info("M9d reload s1: room A live {} saved {} | reloaded chunk {} | reopened live"
                            + " {} restored {} | outside {} sent {} | chunk now {}", fmt(before[0]), fmt(before[1]),
                            fmt(before[2]), fmt(after), r.restored(), fmt(r.outsideT()), fmt(r.sentT()),
                            fmt(AirflowShipRun.saved(level, a)));
                    helper.assertTrue(r.restored(), "s1: the reopened region is built from its save");
                    helper.assertTrue(after > 0.5 * before[1], "s1: room A is still warm: " + after + " (saved "
                            + before[1] + ")");
                    cleanup.run();
                })
                .thenSucceed();
    }

    /**
     * S1 flies away and back: with nobody near its region retires after its grace and saves; the ship moves into
     * colder air (higher, and midwinter); reopened, room A's offset is its saved one decayed at the tiles' tau, over
     * the outside air the region was built over (M9f f3: not the outside air at the read, which the weather field may
     * have moved since).
     */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_save_flight",
            timeoutTicks = 2400)
    public static void s1CabinFliesAwayAndBackStillWarm(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        dev.brights0ng.meteodyne.climate.SeasonSource.setOverride(0.375); // midsummer
        Live l = open(helper, Kind.S1_CABIN, 0, 0);
        ServerSubLevel[] ship = {l.ship()};
        BlockPos a = at(l, ROOM_A.getX(), ROOM_A.getY(), ROOM_A.getZ());
        double[] v = new double[6];
        v[4] = Double.NaN;
        long[] t = new long[2];
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                dev.brights0ng.meteodyne.climate.SeasonSource.clearOverride();
                close(helper, l);
            }
        };
        holding(helper, ship, l.at(), done, cleanup, 2400);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    AirflowShipRegions.Region r = l.region();
                    helper.assertTrue(running(r), "waiting for S1's region");
                    helper.assertTrue(liveA(level, ship[0], r) > SAVED_WARM, "waiting for room A to warm");
                })
                .thenExecute(() -> {
                    v[0] = l.region().outsideT();
                    l.ships().keepForTests(ship[0], false); // nobody near: its grace starts
                })
                .thenWaitUntil(() -> helper.assertTrue(l.region() == null
                        && !Double.isNaN(AirflowShipRun.saved(level, a)), "waiting for it to retire and save"))
                .thenExecute(() -> {
                    v[1] = AirflowShipRun.saved(level, a);
                    t[0] = level.getGameTime();
                    // Away: higher, and into midwinter
                    l.at().add(0, 64, 0);
                    dev.brights0ng.meteodyne.climate.SeasonSource.setOverride(0.875);
                })
                .thenIdle(100)
                .thenExecute(() -> l.ships().keepForTests(ship[0], true)) // back: someone near again
                .thenWaitUntil(() -> {
                    AirflowShipRegions.Region r = l.region();
                    if (r != null && Double.isNaN(v[4]) && !Double.isNaN(r.sentT())) {
                        v[4] = r.sentT(); // M9f f3: the outside air it is built and restored over
                    }
                    helper.assertTrue(running(r), "waiting for it to reopen");
                })
                .thenExecute(() -> {
                    AirflowShipRegions.Region r = l.region();
                    t[1] = level.getGameTime();
                    v[2] = r.outsideT();
                    // M9f f3: room A's offset from the outside air the region was restored over, not from the outside
                    // air now: the weather field can move the outside air between the build and this read (the
                    // season set back half a year in one tick: its anomaly steps as its normals catch up), and the
                    // room's air doesn't jump with it, so "now" counted that move as a wrong restore
                    v[3] = frame(level, Vec3.atCenterOf(ShipScenes.plot(ship[0], -3, 2, 0))) - v[4];
                    double expected = v[1] * Math.exp(-(t[1] - t[0]) / dev.brights0ng.meteodyne.airflow.AirflowSaved.TAU_TICKS);
                    Meteodyne.LOGGER.info("M9d flight s1: outside {} -> {} | room A saved {} at retiring, {} ticks"
                                    + " later expected {} (tau {} ticks), reopened {} over {} restored {}", fmt(v[0]),
                            fmt(v[2]), fmt(v[1]), t[1] - t[0], fmt(expected),
                            dev.brights0ng.meteodyne.airflow.AirflowSaved.TAU_TICKS, fmt(v[3]), fmt(v[4]), r.restored());
                    helper.assertTrue(r.restored(), "s1: reopened from its save");
                    helper.assertTrue(v[2] < v[0] - 2, "s1: the outside air is colder where it went: " + v[2] + " vs "
                            + v[0]);
                    helper.assertTrue(Math.abs(v[3] - expected) < 0.15 * expected,
                            "s1: room A's offset is its saved one decayed at tau: " + v[3] + " vs " + expected);
                    cleanup.run();
                })
                .thenSucceed();
    }

    /** A ship removed and assembled again in the same plot opens fresh: the removal cleared its plot chunks' saves. */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_save_reassembly",
            timeoutTicks = 2000)
    public static void s1ReassembledOpensFresh(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Live l = open(helper, Kind.S1_CABIN, 0, 0);
        ServerSubLevel[] ship = {l.ship()};
        BlockPos a = at(l, ROOM_A.getX(), ROOM_A.getY(), ROOM_A.getZ());
        long[] plot = {0, 0};
        long[] cleared = {0};
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                l.ships().keepForTests(ship[0], false);
                if (!ship[0].isRemoved()) {
                    ShipScenes.remove(helper, ship[0]);
                }
                l.session().stop();
                WindSources.setOverride(l.windBefore());
            }
        };
        holding(helper, ship, l.at(), done, cleanup, 2000);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    AirflowShipRegions.Region r = l.ships().regionOf(ship[0]);
                    helper.assertTrue(running(r), "waiting for S1's region");
                    helper.assertTrue(liveA(level, ship[0], r) > SAVED_WARM, "waiting for room A to warm");
                })
                .thenExecute(() -> l.ships().regionOf(ship[0]).slot().requestSave())
                .thenWaitUntil(() -> helper.assertTrue(!Double.isNaN(AirflowShipRun.saved(level, a)),
                        "waiting for the save"))
                .thenExecute(() -> {
                    plot[0] = ship[0].getPlot().plotPos.toLong();
                    cleared[0] = l.ships().counts()[5];
                    l.ships().keepForTests(ship[0], false);
                    ShipScenes.remove(helper, ship[0]); // disassembled: removed for good
                    helper.assertTrue(l.ships().counts()[5] > cleared[0], "s1: the removal cleared its plot chunks'"
                            + " saves");
                    Scene again = ShipScenes.build(helper, Kind.S1_CABIN);
                    ship[0] = again.ship();
                    plot[1] = ship[0].getPlot().plotPos.toLong();
                    l.ships().keepForTests(ship[0], true);
                })
                .thenWaitUntil(() -> helper.assertTrue(running(l.ships().regionOf(ship[0])),
                        "waiting for the reassembled ship's region"))
                .thenExecute(() -> {
                    AirflowShipRegions.Region r = l.ships().regionOf(ship[0]);
                    Meteodyne.LOGGER.info("M9d reassembly s1: same plot {} | restored {} | room A {}",
                            plot[0] == plot[1], r.restored(), fmt(liveA(level, ship[0], r)));
                    helper.assertTrue(!r.restored(), "s1: the reassembled ship's region opens fresh");
                    cleanup.run();
                })
                .thenSucceed();
    }

    /** A region retires after its grace with nobody near, and at once when its ship is removed. */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_life", timeoutTicks = 2400)
    public static void aShipRegionRetiresAfterItsGraceAndAtOnceWhenRemoved(GameTestHelper helper) {
        Live l = open(helper, Kind.S1_CABIN, 0, 0);
        Scene second = ShipScenes.build(helper, Kind.S1_CABIN);
        l.ships().keepForTests(second.ship(), true);
        long[] left = {-1};
        long[] counts = new long[5];
        boolean[] done = {false, false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                if (!done[1]) {
                    ShipScenes.remove(helper, second.ship());
                }
                close(helper, l);
            }
        };
        Vector3d secondAt = new Vector3d(second.ship().logicalPose().position());
        helper.onEachTick(() -> {
            if (!done[0]) {
                hold(helper, l.ship(), l.at());
                if (!done[1]) {
                    hold(helper, second.ship(), secondAt);
                }
            }
            if (!done[0] && helper.getTick() >= 2390) {
                cleanup.run();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(running(l.region())
                        && running(l.ships().regionOf(second.ship())), "waiting for both ships' regions"))
                .thenExecute(() -> {
                    counts[0] = l.ships().counts()[2];
                    done[1] = true;
                    ShipScenes.remove(helper, second.ship()); // removed: its region retires at once
                    left[0] = helper.getTick();
                })
                .thenWaitUntil(() -> helper.assertTrue(l.ships().regionOf(second.ship()) == null,
                        "waiting for the removed ship's region to retire"))
                .thenExecute(() -> {
                    long took = helper.getTick() - left[0];
                    helper.assertTrue(took <= 2 * AirflowShipRegionsTicks.SCAN, "the removed ship's region retires at"
                            + " its next scan: " + took + " ticks");
                    helper.assertTrue(l.ships().counts()[2] == counts[0] + 1, "counted as a removal");
                    helper.assertTrue(running(l.region()), "the other ship's region runs on");
                    l.ships().keepForTests(l.ship(), false); // nobody near from now on
                    left[0] = helper.getTick();
                })
                .thenWaitUntil(() -> helper.assertTrue(l.region() == null, "waiting for the grace to run out"))
                .thenExecute(() -> {
                    long took = helper.getTick() - left[0];
                    helper.assertTrue(took >= 600 && took <= 600 + 2 * AirflowShipRegionsTicks.SCAN,
                            "the region retires 30 s after the last one near left: " + took + " ticks");
                    cleanup.run();
                })
                .thenSucceed();
    }

    // ---- acceptance: Bright's must-work scenarios (M9e, decision 8) ----

    /** How warm a heated room must be over the outside air to count as warm, C. */
    private static final double WARM_ROOM = 5;
    /** How near the outside air a hold must stay to keep food, C. */
    private static final double HOLD_NEAR = 0.5;

    /** Scenario 1: S1 cruising at 12 m/s, capped to 8: its furnace warms the closed cabin, room A. */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_accept_cruise",
            timeoutTicks = 2000)
    public static void s1AFurnaceWarmsTheClosedCabinInFlight(GameTestHelper helper) {
        Live l = open(helper, Kind.S1_CABIN, 12, 0);
        whenRunning(helper, l, r -> {
            double speed = Math.hypot(r.sentWindX(), r.sentWindZ());
            helper.assertTrue(Math.abs(speed - 8.0) < 1e-6, "cruise: 12 m/s is capped to 8.0: " + speed);
            AirflowShipRun run = AirflowShipRun.of(r, r.sentWindX(), r.sentWindZ()).until(CHECK_SECONDS);
            double a = mean(run, l.ship(), room(l.scene(), "roomA"));
            Meteodyne.LOGGER.info("M9e accept cruise s1 {} s at {} m/s: roomA {} | {} boxes, {} ms/step",
                    CHECK_SECONDS, fmt(speed), fmt(a), run.boxes(), fmt(run.stepMs()));
            helper.assertTrue(a > WARM_ROOM, "cruise: the furnace warms the closed cabin: " + a);
            sound(helper, "cruise", r, run);
        });
    }

    /**
     * Scenario 4: a hangar shelters a moored ship. S2 in a 12 m/s wind, then a world roof over it (M9a's hangar):
     * the wind against it drops, and the engine room, open through its hatch, ends warmer in the hangar than in the
     * open wind.
     */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_accept_hangar",
            timeoutTicks = 2000)
    public static void s2AHangarSheltersTheShipFromTheWind(GameTestHelper helper) {
        Live l = open(helper, Kind.S2_ENGINE, 12, 0);
        whenRunning(helper, l, r -> {
            double[] open = l.ships().airNow(r);
            int[] roof = hangar(helper, l.ship());
            try {
                double[] sheltered = l.ships().airNow(r);
                double openSpeed = Math.hypot(open[1], open[2]), hangarSpeed = Math.hypot(sheltered[1], sheltered[2]);
                AirflowShipRun windy = AirflowShipRun.of(r, open[1], open[2]).until(CHECK_SECONDS);
                AirflowShipRun inside = AirflowShipRun.of(r, sheltered[1], sheltered[2]).until(CHECK_SECONDS);
                Box engine = room(l.scene(), "engine");
                double w = mean(windy, l.ship(), engine), h = mean(inside, l.ship(), engine);
                Meteodyne.LOGGER.info("M9e accept hangar s2 {} s: wind open {} m/s, in the hangar {} m/s | engine"
                        + " room open {} in the hangar {}", CHECK_SECONDS, fmt(openSpeed), fmt(hangarSpeed), fmt(w),
                        fmt(h));
                helper.assertTrue(hangarSpeed < openSpeed, "hangar: the wind against the ship drops under the roof: "
                        + hangarSpeed + " vs " + openSpeed);
                helper.assertTrue(h > w, "hangar: the engine room (open hatch) is warmer in the hangar than in the"
                        + " open wind: " + h + " vs " + w);
                sound(helper, "hangar", r, windy, inside);
            } finally {
                for (int x = roof[0]; x <= roof[2]; x++) {
                    for (int z = roof[1]; z <= roof[3]; z++) {
                        helper.getLevel().setBlock(new BlockPos(x, roof[4], z), Blocks.AIR.defaultBlockState(), 2);
                    }
                }
            }
        });
    }

    /**
     * Scenario 6 (decision 5): a house assembled into a ship opens fresh. A small plank house in the world with a lit
     * furnace, its world tile running until the room is warm (the game test server outruns the air thread, so the
     * timeout is long); the furnace put out and the house assembled into a ship
     * (Sable's assembly): the ship's region opens with no save, its room at the outside air, nothing carried over from
     * the world tile.
     */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_accept_house",
            timeoutTicks = 20_000)
    public static void aHouseAssembledIntoAShipOpensFresh(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        WindColumn windBefore = WindSources.override();
        WindSources.setOverride(WindColumn.uniform(0, 0));
        AirflowShipRun.Session session = AirflowShipRun.start(level);
        // The house: a 5x5x5 plank shell (floor, walls, roof) around a 3x3x3 room, the furnace in a corner
        BlockPos base = helper.absolutePos(new BlockPos(4, 1, 4));
        List<BlockPos> blocks = new ArrayList<>();
        for (int y = 0; y <= 4; y++) {
            for (int z = 0; z <= 4; z++) {
                for (int x = 0; x <= 4; x++) {
                    boolean room = x >= 1 && x <= 3 && y >= 1 && y <= 3 && z >= 1 && z <= 3;
                    BlockPos p = base.offset(x, y, z);
                    level.setBlock(p, room ? Blocks.AIR.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState(),
                            3);
                    if (!room) {
                        blocks.add(p);
                    }
                }
            }
        }
        BlockPos fire = base.offset(1, 1, 1);
        level.setBlock(fire, Blocks.FURNACE.defaultBlockState().setValue(
                net.minecraft.world.level.block.AbstractFurnaceBlock.LIT, true), 3);
        blocks.add(fire);
        BlockPos middle = base.offset(2, 2, 2), anchor = base.offset(2, 0, 2);
        session.anchorAt(Vec3.atCenterOf(middle));
        // A stand-in 24 blocks off: its chunk ticket loads the tiles around the house (a world tile opens once they
        // are), and it is no body of the house or the ship
        session.standIn("house", Vec3.atBottomCenterOf(middle.offset(24, -1, 0)));
        ServerSubLevel[] ship = {null};
        Vector3d[] at = {null};
        double[] world = {Double.NaN};
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                if (ship[0] != null) {
                    session.ships().keepForTests(ship[0], false);
                    if (!ship[0].isRemoved()) {
                        ShipScenes.remove(helper, ship[0]);
                    }
                }
                session.removeStandIn("house");
                session.stop();
                WindSources.setOverride(windBefore);
            }
        };
        helper.onEachTick(() -> {
            if (!done[0] && ship[0] != null) {
                hold(helper, ship[0], at[0]);
            }
            if (!done[0] && helper.getTick() >= 19_990) {
                cleanup.run();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> {
                    AirflowTemperatures.Reading r = AirflowTemperatures.at(level, middle.getX() + 0.5,
                            middle.getY() + 0.5, middle.getZ() + 0.5);
                    helper.assertTrue(r != null && r.source() == AirflowTemperatures.Source.LIVE,
                            "waiting for the house's world tile");
                    world[0] = r.celsius() - Temperature.at(level, middle);
                    helper.assertTrue(world[0] > WARM_ROOM, "waiting for the house to warm: " + world[0]);
                })
                .thenExecute(() -> {
                    level.setBlock(fire, level.getBlockState(fire).setValue(
                            net.minecraft.world.level.block.AbstractFurnaceBlock.LIT, false), 3);
                    ship[0] = dev.ryanhcode.sable.api.SubLevelAssemblyHelper.assembleBlocks(level, anchor, blocks,
                            new dev.ryanhcode.sable.companion.math.BoundingBox3i(base, base.offset(4, 4, 4)));
                    at[0] = new Vector3d(ship[0].logicalPose().position());
                    session.anchorAt(null);
                    session.ships().keepForTests(ship[0], true);
                })
                .thenWaitUntil(() -> helper.assertTrue(running(session.ships().regionOf(ship[0])),
                        "waiting for the assembled ship's region"))
                .thenExecute(() -> {
                    try {
                        AirflowShipRegions.Region r = session.ships().regionOf(ship[0]);
                        BlockPos plotMiddle = ship[0].getPlot().getCenterBlock().offset(middle.subtract(anchor));
                        double saved = AirflowShipRun.saved(level, plotMiddle);
                        double live = frame(level, Vec3.atCenterOf(plotMiddle)) - r.outsideT();
                        Meteodyne.LOGGER.info("M9e accept house: world room {} | ship restored {} plot save {} room"
                                + " {}", fmt(world[0]), r.restored(), fmt(saved), fmt(live));
                        helper.assertTrue(!r.restored() && Double.isNaN(saved),
                                "house: the ship's region opens with no save");
                        helper.assertTrue(Math.abs(live) < HOLD_NEAR, "house: the ship's room opens at the outside"
                                + " air, nothing carried from the world tile: " + live + " (the house was " + world[0]
                                + ")");
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /** Scenario 7's long run, s (10 minutes). */
    private static final double DOORWAY_LONG = 600;
    /** The least the cabin rises through the open doorway at 60 s and at 10 minutes, C (measured 22.4 and 24.7). */
    private static final double DOORWAY_OPEN_60 = 10, DOORWAY_OPEN_600 = 15;
    /** The open cabin's rise over the shut one's, at least, at 10 minutes (measured 24.7 against 0.03). */
    private static final double DOORWAY_RATIO = 20;

    /**
     * Scenario 7 (decision 19, amending 8): an engine room warms the cabin beside it through an open doorway. Two ships
     * of plank walls, the same but for the door: an engine room (3x3x4 air, a lit furnace) and a cabin (3x3x4 air)
     * sharing a one-block wall with an oak door in it, open on one and shut on the other. Held level at cruise (12 m/s,
     * capped to 8); the cabin's mean rise over the outside air is read at 60 s and at 10 minutes.
     */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_accept_doorway",
            timeoutTicks = 4000)
    public static void anEngineRoomWarmsTheCabinThroughAnOpenDoorway(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        WindColumn windBefore = WindSources.override();
        WindSources.setOverride(WindColumn.uniform(12, 0));
        AirflowShipRun.Session session = AirflowShipRun.start(level);
        BlockPos[] bases = {helper.absolutePos(new BlockPos(2, 1, 2)), helper.absolutePos(new BlockPos(2, 1, 20))};
        ServerSubLevel[] ships = new ServerSubLevel[2];
        Vector3d[] at = new Vector3d[2];
        BlockPos[] anchors = new BlockPos[2];
        for (int i = 0; i < 2; i++) {
            BlockPos base = bases[i];
            List<BlockPos> blocks = doorwayShip(level, base, i == 0);
            anchors[i] = base.offset(5, 0, 2);
            ships[i] = dev.ryanhcode.sable.api.SubLevelAssemblyHelper.assembleBlocks(level, anchors[i], blocks,
                    new dev.ryanhcode.sable.companion.math.BoundingBox3i(base, base.offset(10, 4, 4)));
            // held up in the open air, as the scenes' ships are (at the ground the wind is sheltered away)
            at[i] = new Vector3d(ships[i].logicalPose().position()).add(0, ShipScenes.HIGH, 0);
            hold(helper, ships[i], at[i]);
            // M9f f3: held loaded. The second ship reaches past the test cell; where the cell's chunks end short of it,
            // Sable unloads it (UNLOADED, its chunk not loaded enough to tick) and its region never opens
            forceLoaded(helper, ships[i], true);
            session.ships().keepForTests(ships[i], true);
        }
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                for (ServerSubLevel ship : ships) {
                    forceLoaded(helper, ship, false);
                    session.ships().keepForTests(ship, false);
                    if (!ship.isRemoved()) {
                        ShipScenes.remove(helper, ship);
                    }
                }
                session.stop();
                WindSources.setOverride(windBefore);
            }
        };
        helper.onEachTick(() -> {
            if (!done[0]) {
                hold(helper, ships[0], at[0]);
                hold(helper, ships[1], at[1]);
            }
            if (!done[0] && helper.getTick() >= 3990) {
                cleanup.run();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(running(session.ships().regionOf(ships[0]))
                        && running(session.ships().regionOf(ships[1])), "waiting for both ships' regions"))
                .thenExecute(() -> {
                    try {
                        double[][] rise = new double[2][2];
                        AirflowShipRegions.Region[] rs = new AirflowShipRegions.Region[2];
                        for (int i = 0; i < 2; i++) {
                            rs[i] = session.ships().regionOf(ships[i]);
                            double speed = Math.hypot(rs[i].sentWindX(), rs[i].sentWindZ());
                            helper.assertTrue(Math.abs(speed - 8.0) < 1e-6, "doorway: cruise capped to 8.0: " + speed);
                            AirflowShipRun run = AirflowShipRun.of(rs[i], rs[i].sentWindX(), rs[i].sentWindZ());
                            BlockPos centre = ships[i].getPlot().getCenterBlock();
                            BlockPos lo = centre.offset(bases[i].offset(6, 1, 1).subtract(anchors[i]));
                            Box cabin = new Box(lo.getX(), lo.getY(), lo.getZ(), lo.getX() + 3, lo.getY() + 2,
                                    lo.getZ() + 2);
                            rise[i][0] = plotMean(run.until(CHECK_SECONDS), cabin);
                            rise[i][1] = plotMean(run.until(DOORWAY_LONG), cabin);
                            Meteodyne.LOGGER.info("M9e accept doorway {}: cabin rise {} at {} s, {} at {} s | {} boxes,"
                                            + " {} ms/step", i == 0 ? "open" : "shut", fmt(rise[i][0]), CHECK_SECONDS,
                                    fmt(rise[i][1]), DOORWAY_LONG, run.boxes(), fmt(run.stepMs()));
                            sound(helper, "doorway " + (i == 0 ? "open" : "shut"), rs[i], run);
                        }
                        helper.assertTrue(rise[0][0] > DOORWAY_OPEN_60 && rise[0][1] > DOORWAY_OPEN_600,
                                "doorway: the engine room warms the cabin through the open door: " + rise[0][0]
                                        + " at 60 s, " + rise[0][1] + " at 10 min");
                        helper.assertTrue(rise[0][1] > DOORWAY_RATIO * Math.max(rise[1][1], 0.01),
                                "doorway: by much more than through the shut door: " + rise[0][1] + " vs "
                                        + rise[1][1]);
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /**
     * Builds scenario 7's ship in the world at {@code base} and returns its blocks: an 11x5x5 plank shell, the engine
     * room's air x 1-4 and the cabin's x 6-9 (y 1-3, z 1-3), the wall between them at x 5 with an oak door at z 2
     * ({@code open} or shut), a lit furnace in the engine room's far corner.
     */
    private static List<BlockPos> doorwayShip(ServerLevel level, BlockPos base, boolean open) {
        List<BlockPos> blocks = new ArrayList<>();
        for (int y = 0; y <= 4; y++) {
            for (int z = 0; z <= 4; z++) {
                for (int x = 0; x <= 10; x++) {
                    boolean air = y >= 1 && y <= 3 && z >= 1 && z <= 3 && x != 0 && x != 5 && x != 10;
                    BlockPos p = base.offset(x, y, z);
                    level.setBlock(p, air ? Blocks.AIR.defaultBlockState() : Blocks.OAK_PLANKS.defaultBlockState(), 3);
                    if (!air) {
                        blocks.add(p);
                    }
                }
            }
        }
        BlockState door = Blocks.OAK_DOOR.defaultBlockState()
                .setValue(net.minecraft.world.level.block.DoorBlock.FACING, net.minecraft.core.Direction.EAST)
                .setValue(net.minecraft.world.level.block.DoorBlock.OPEN, open);
        BlockPos low = base.offset(5, 1, 2), high = low.above();
        level.setBlock(low, door.setValue(net.minecraft.world.level.block.DoorBlock.HALF,
                net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER), 18);
        level.setBlock(high, door.setValue(net.minecraft.world.level.block.DoorBlock.HALF,
                net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER), 18);
        blocks.add(low);
        blocks.add(high);
        BlockPos fire = base.offset(1, 1, 1);
        level.setBlock(fire, Blocks.FURNACE.defaultBlockState().setValue(
                net.minecraft.world.level.block.AbstractFurnaceBlock.LIT, true), 3);
        blocks.add(fire);
        return blocks;
    }

    /** A plot box's mean offset over its air cells in a run, C. */
    private static double plotMean(AirflowShipRun run, Box in) {
        double sum = 0;
        int n = 0;
        for (int y = in.y0(); y <= in.y1(); y++) {
            for (int z = in.z0(); z <= in.z1(); z++) {
                for (int x = in.x0(); x <= in.x1(); x++) {
                    sum += run.t(new BlockPos(x, y, z)) - run.background();
                    n++;
                }
            }
        }
        return sum / n;
    }

    /**
     * Ported by Claude (M9f) from HeatShipGameTests.lavaAboardCountsWithNobodyNear (weather phase 8f): lava aboard heats
     * the air over it, hot from the region's first frames (its dynamic start). LEGACY's "with nobody near" (a ship was
     * its own anchor) gave way to M9b's rule, a ship region runs while a player is near
     * ({@link #aShipRegionRetiresAfterItsGraceAndAtOnceWhenRemoved}); here the test keeps it. LEGACY's lava lay on an
     * open deck; AIRFLOW reads open deck air as outside (the background), so here the air over it is a pocket walled
     * and roofed in stone.
     */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_lava", timeoutTicks = 2000)
    public static void lavaAboardHeatsTheAirOverIt(GameTestHelper helper) {
        WindColumn before = WindSources.override();
        WindSources.setOverride(WindColumn.uniform(0, 0));
        AirflowShipRun.Session session = AirflowShipRun.start(helper.getLevel());
        ServerSubLevel ship = ShipScenes.spawn(helper);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                ShipScenes.set(ship, x, 0, z, Blocks.STONE.defaultBlockState());
                boolean rim = x != 0 || z != 0;
                ShipScenes.set(ship, x, 1, z, rim ? Blocks.STONE.defaultBlockState() : Blocks.LAVA.defaultBlockState());
                ShipScenes.set(ship, x, 2, z, rim ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState());
                ShipScenes.set(ship, x, 3, z, Blocks.STONE.defaultBlockState());
            }
        }
        ship.updateLastPose();
        session.ships().keepForTests(ship, true);
        Vector3d at = new Vector3d(ship.logicalPose().position());
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                session.ships().keepForTests(ship, false);
                ShipScenes.remove(helper, ship);
                session.stop();
                WindSources.setOverride(before);
            }
        };
        helper.onEachTick(() -> {
            if (!done[0]) {
                hold(helper, ship, at);
            }
            if (!done[0] && helper.getTick() >= 1990) {
                cleanup.run();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(running(session.ships().regionOf(ship)),
                        "waiting for the ship's region"))
                .thenExecute(() -> {
                    try {
                        AirflowShipRegions.Region r = session.ships().regionOf(ship);
                        double over = frame(helper.getLevel(), Vec3.atCenterOf(ShipScenes.plot(ship, 0, 2, 0)))
                                - r.outsideT();
                        Meteodyne.LOGGER.info("M9f ship lava: over the lava aboard {} (LEGACY's bar: over 5)",
                                fmt(over));
                        helper.assertTrue(over > 5, "hot over the lava aboard from the first frames: " + over);
                        sound(helper, "lava aboard", r);
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /**
     * Written by Claude (M9f f3): an autosave with a ship's region running. Once the region has written its air into
     * its plot chunks, the server saves everything (the autosave's path) mid-run: the same region steps on within
     * {@link #SAVE_BACK_TICKS} ticks, and its plot chunks' air save is still there, unchanged but for its decay.
     */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_autosave", timeoutTicks = 2000)
    public static void aShipsAirRunsOnThroughAnAutosave(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Live l = open(helper, Kind.S1_CABIN, 0, 0);
        BlockPos a = at(l, ROOM_A.getX(), ROOM_A.getY(), ROOM_A.getZ());
        long[] saved = {-1};
        long[] before = new long[2];
        double[] plot = new double[2];
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                close(helper, l);
            }
        };
        holding(helper, new ServerSubLevel[] {l.ship()}, l.at(), done, cleanup, 2000);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    AirflowShipRegions.Region r = l.region();
                    helper.assertTrue(running(r), "waiting for S1's region");
                    helper.assertTrue(liveA(level, l.ship(), r) > SAVED_WARM, "waiting for room A to warm");
                })
                .thenExecute(() -> l.region().slot().requestSave())
                .thenWaitUntil(() -> helper.assertTrue(!Double.isNaN(AirflowShipRun.saved(level, a)),
                        "waiting for the region's air save in its plot chunks"))
                .thenExecute(() -> {
                    AirflowShipRegions.Region r = l.region();
                    before[0] = r.id();
                    before[1] = r.slot().steps();
                    plot[0] = AirflowShipRun.saved(level, a);
                    saved[0] = level.getGameTime();
                    level.getServer().saveEverything(true, false, false); // what the autosave calls
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(level.getGameTime() - saved[0] <= SAVE_BACK_TICKS,
                            "the ship's region steps again within " + SAVE_BACK_TICKS + " ticks of the save");
                    AirflowShipRegions.Region r = l.region();
                    helper.assertTrue(running(r) && r.slot().steps() > before[1],
                            "waiting for the ship's region to step after the save");
                })
                .thenExecute(() -> {
                    try {
                        AirflowShipRegions.Region r = l.region();
                        plot[1] = AirflowShipRun.saved(level, a);
                        long ticks = level.getGameTime() - saved[0];
                        Meteodyne.LOGGER.info("M9f autosave: region {} -> {}, stepping {} ticks after the save; room A's"
                                        + " plot save {} -> {}; counts {}", before[0], r.id(), ticks, fmt(plot[0]),
                                fmt(plot[1]), java.util.Arrays.toString(l.ships().counts()));
                        helper.assertTrue(r.id() == before[0], "the save leaves the same region running: " + before[0]
                                + " -> " + r.id());
                        helper.assertTrue(Math.abs(plot[1] - plot[0]) < 0.01 * Math.abs(plot[0]),
                                "room A's plot save is kept through the save: " + plot[0] + " -> " + plot[1]);
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /** How soon after a save a ship's region must be stepping again, ticks (M9f f3). */
    private static final int SAVE_BACK_TICKS = 200;

    // ---- big ships (M9d) ----

    /** Game time the S4 border gate steps, s. */
    private static final double S4_SECONDS = 300;
    /** The test heater below S4's deck, west of the cut between x -9 and -8 (5 blocks from it). */
    private static final BlockPos S4_HEATER = new BlockPos(-14, 1, 0);
    /** The most S4's tiles' combined budget may miss by with no exchange terms (the brief's 0.5 %). */
    private static final double S4_COMBINED = 0.005;

    /**
     * S4 with one heater: its cabins' furnaces put out, a lit furnace below the deck at {@link #S4_HEATER};
     * its tiles grouped by {@code mode}.
     */
    private static Live openS4(GameTestHelper helper, AirflowMerge.Mode mode) {
        Live l = open(helper, Kind.S4_LARGE, 0, 0);
        forceLoaded(helper, l.ship(), true);
        l.ships().mergeForTests(mode);
        for (BlockPos fire : l.scene().sources()) { // put out: the same block (a block taken away can split the ship)
            ShipScenes.set(l.ship(), fire.getX(), fire.getY(), fire.getZ(), ShipScenes.get(l.ship(), fire.getX(),
                    fire.getY(), fire.getZ()).setValue(net.minecraft.world.level.block.AbstractFurnaceBlock.LIT, false));
        }
        ShipScenes.set(l.ship(), S4_HEATER.getX(), S4_HEATER.getY(), S4_HEATER.getZ(),
                Blocks.FURNACE.defaultBlockState().setValue(
                        net.minecraft.world.level.block.AbstractFurnaceBlock.LIT, true));
        return l;
    }

    /**
     * Holds a ship loaded (or lets it go): Sable unloads a ship that reaches a world chunk not loaded enough to tick, and
     * the test cell's chunks don't reach the ends of S4's 80-long hull, nor (wherever the cell falls against the chunk
     * grid) always the doorway test's second ship (M9f f3). A force-load ticket keeps it.
     */
    private static void forceLoaded(GameTestHelper helper, ServerSubLevel ship, boolean force) {
        ServerSubLevelContainer container = SubLevelContainer.getContainer(helper.getLevel());
        if (force) {
            container.addForceLoadTicket(ship,
                    dev.ryanhcode.sable.api.sublevel.ticket.SubLevelLoadingTicketType.COMMAND_FORCED,
                    net.minecraft.util.Unit.INSTANCE);
        } else {
            container.removeForceLoadTicket(ship,
                    dev.ryanhcode.sable.api.sublevel.ticket.SubLevelLoadingTicketType.COMMAND_FORCED,
                    net.minecraft.util.Unit.INSTANCE);
        }
    }

    /** Runs {@code body} once all of S4's regions run, then cleans up (as {@link #whenRunning}) and lets go of its chunks. */
    private static void whenAllRunning(GameTestHelper helper, Live l,
                                       Consumer<List<AirflowShipRegions.Region>> body) {
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                forceLoaded(helper, l.ship(), false);
                close(helper, l);
            }
        };
        helper.onEachTick(() -> {
            if (!done[0]) {
                hold(helper, l.ship(), l.at());
            }
            if (!done[0] && helper.getTick() >= 1990) {
                cleanup.run();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> {
                    List<AirflowShipRegions.Region> rs = l.ships().regionsOf(l.ship());
                    helper.assertTrue(!rs.isEmpty() && rs.stream().allMatch(AirflowShipSceneGameTests::running),
                            "waiting for the ship's regions to run: " + rs.size());
                })
                .thenExecute(() -> {
                    try {
                        body.accept(l.ships().regionsOf(l.ship()));
                    } catch (RuntimeException e) {
                        Meteodyne.LOGGER.error("M9d AIRFLOW s4: the check threw", e);
                        throw e;
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /** A box's mean offset over its air cells, each read from the run whose box holds it, C. */
    private static double mean(List<AirflowShipRun> runs, ServerSubLevel ship, Box in) {
        double sum = 0;
        int n = 0;
        for (int y = in.y0(); y <= in.y1(); y++) {
            for (int z = in.z0(); z <= in.z1(); z++) {
                for (int x = in.x0(); x <= in.x1(); x++) {
                    if (!ShipScenes.isAir(ship, x, y, z)) {
                        continue;
                    }
                    BlockPos p = ShipScenes.plot(ship, x, y, z);
                    for (AirflowShipRun run : runs) {
                        if (run.contains(p)) {
                            sum += run.t(p) - run.background();
                            n++;
                            break;
                        }
                    }
                }
            }
        }
        return n == 0 ? Double.NaN : sum / n;
    }

    /**
     * S4 cut at the tile border (merging off; the brief's gate): its 80-long hull is two running tiles along x, the
     * cut through the space below the deck between x -9 and -8, with one heater west of it. Its tiles stepped together
     * for {@link #S4_SECONDS} against the uncut hull from the same spec: the border carries 5–47 % of the heater's
     * energy, the tiles' combined budget closes within 0.5 % with no exchange terms (theirs cancel), and the rooms' means
     * either side of the cut are reported, cut and uncut.
     */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_s4_cut", timeoutTicks = 2000)
    public static void s4CutAtTheTileBorderCarriesTheHeatAcross(GameTestHelper helper) {
        Live l = openS4(helper, AirflowMerge.Mode.OFF);
        whenAllRunning(helper, l, rs -> {
            int[] layout = l.ships().layoutOf(l.ship());
            helper.assertTrue(rs.size() == 2 && layout[0] == 8 && layout[1] == 2,
                    "S4: 8 tiles, 2 with simulated air, 2 regions: " + java.util.Arrays.toString(layout));
            BlockPos heater = at(l, S4_HEATER.getX(), S4_HEATER.getY(), S4_HEATER.getZ());
            List<AirflowShipRun> cut = new ArrayList<>();
            AirflowShipRun west = null;
            for (AirflowShipRegions.Region r : rs) {
                AirflowShipRun run = AirflowShipRun.of(r, 0, 0);
                cut.add(run);
                if (run.contains(heater)) {
                    west = run;
                }
            }
            helper.assertTrue(west != null, "the heater is in a tile");
            AirflowShipRun uncut = AirflowShipRun.of(l.ships().wholeSpec(l.ship()));
            AirflowShipRun.together(S4_SECONDS, cut.toArray(AirflowShipRun[]::new));
            uncut.until(S4_SECONDS);
            double heaterJ = 0, exchange = 0;
            for (AirflowShipRun run : cut) {
                heaterJ += run.budget()[0];
                exchange += run.exchanged();
            }
            double share = west.exchanged() / heaterJ;
            double combined = AirflowShipRun.combinedResidual(cut.toArray(AirflowShipRun[]::new));
            Box below = room(l.scene(), "belowDeck");
            Box westSide = new Box(below.x0(), below.y0(), below.z0(), -9, below.y1(), below.z1());
            Box eastSide = new Box(-8, below.y0(), below.z0(), below.x1(), below.y1(), below.z1());
            double cutW = mean(cut, l.ship(), westSide), cutE = mean(cut, l.ship(), eastSide);
            double uncutW = mean(uncut, l.ship(), westSide), uncutE = mean(uncut, l.ship(), eastSide);
            StringBuilder boxes = new StringBuilder();
            for (AirflowShipRun run : cut) {
                boxes.append(java.util.Arrays.toString(run.box())).append(' ').append(run.boxes()).append(" boxes ")
                        .append(String.format(Locale.ROOT, "%.2f", run.stepMs())).append(" ms/step; ");
            }
            Meteodyne.LOGGER.info("M9d AIRFLOW s4 cut {} s: layout {} | tiles {}| uncut {} {} boxes {} ms/step | heater"
                            + " {} J, border {} J ({} %), sum of exchanges {} J | combined residual {}, tiles' own {}"
                            + " {} | belowDeck west cut {} uncut {}, east cut {} uncut {}",
                    S4_SECONDS, java.util.Arrays.toString(layout), boxes,
                    java.util.Arrays.toString(uncut.box()), uncut.boxes(),
                    String.format(Locale.ROOT, "%.2f", uncut.stepMs()), round(heaterJ), round(west.exchanged()),
                    round(100 * share), round(exchange), combined, cut.get(0).residual(), cut.get(1).residual(),
                    round(cutW), round(uncutW), round(cutE), round(uncutE));
            helper.assertTrue(share >= 0.05 && share <= 0.47,
                    "S4: the border carries 5-47 % of the heater's energy: " + round(100 * share) + " %");
            helper.assertTrue(combined <= S4_COMBINED, "S4: the tiles' combined budget closes within 0.5 % with no"
                    + " exchange terms: " + combined);
            helper.assertTrue(cutW > cutE && uncutW > uncutE, "S4: west of the cut, by the heater, is the warmer side");
            for (AirflowShipRun run : cut) {
                helper.assertTrue(run.desyncs() == 0, "S4: no desyncs in the copies");
            }
            for (AirflowShipRegions.Region r : rs) {
                AirflowRuntime.Slot slot = r.slot();
                helper.assertTrue(slot.failures() == 0 && slot.counters().desyncs() == 0,
                        "S4: the live regions never failed: " + slot.failure());
            }
        });
    }

    /** S4 under LINKED (decision 18): its two tiles join through the space below the deck, so they run as one region. */
    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "airflow_ship_s4_linked",
            timeoutTicks = 2000)
    public static void s4MergesIntoOneRegionUnderLinked(GameTestHelper helper) {
        Live l = openS4(helper, AirflowMerge.Mode.LINKED);
        whenAllRunning(helper, l, rs -> {
            int[] layout = l.ships().layoutOf(l.ship());
            int[] box = rs.get(0).box();
            Meteodyne.LOGGER.info("M9d AIRFLOW s4 linked: layout {} | region {}", java.util.Arrays.toString(layout),
                    java.util.Arrays.toString(box));
            helper.assertTrue(rs.size() == 1 && layout[1] == 2 && box[3] > AirflowShipRegions.MAX_X,
                    "S4 merges into one region across its 2 tiles: " + java.util.Arrays.toString(layout) + " "
                            + java.util.Arrays.toString(box));
            sound(helper, "S4 linked", rs.get(0));
        });
    }

    /** The manager's scan period, ticks (as {@code AirflowShipRegions.SCAN_TICKS}). */
    private static final class AirflowShipRegionsTicks {
        static final int SCAN = 20;
    }

    // ---- report-only ----

    /** The report tests, with {@code -Pmeteodyne.shipScenes}; none without it. */
    @GameTestGenerator
    public static List<TestFunction> reports() {
        List<TestFunction> out = new ArrayList<>();
        if (System.getProperty("meteodyne.shipScenes") == null) {
            return out;
        }
        for (Kind kind : List.of(Kind.S1_CABIN, Kind.S2_ENGINE, Kind.S3_HOLD)) {
            for (State state : State.values()) {
                String name = (kind.id + "_" + state.id).replace('-', '_');
                out.add(new TestFunction("airflow_ship_report_" + name, "airflowshipscenegametests.airflow_" + name,
                        TEMPLATE, 2400, 0, true, h -> report(h, kind, state)));
            }
        }
        return out;
    }

    /** M9e: game time each recording runs, ticks (10 minutes, as the report states). */
    private static final int RECORD_TICKS = 12_000;

    /**
     * The ship recordings for e2's lever replays (M9e, report-only), with {@code -Pmeteodyne.shipRecord}; none without
     * it. S1–S4, each moored and at cruise (12 m/s, capped to 8), as the server runs them (S4 under the default
     * merging, one region), with a stand-in aboard in the first room.
     */
    @GameTestGenerator
    public static List<TestFunction> recordings() {
        List<TestFunction> out = new ArrayList<>();
        if (System.getProperty("meteodyne.shipRecord") == null) {
            return out;
        }
        for (Kind kind : List.of(Kind.S1_CABIN, Kind.S2_ENGINE, Kind.S3_HOLD, Kind.S4_LARGE)) {
            for (State state : List.of(State.MOORED, State.CRUISE12)) {
                String name = (kind.id + "_" + state.id).replace('-', '_');
                out.add(new TestFunction("airflow_ship_record_" + name, "airflowshipscenegametests.record_" + name,
                        TEMPLATE, RECORD_TICKS + 4000, 0, true, h -> record(h, kind, state)));
            }
        }
        return out;
    }

    /** One scene in one state recorded for {@link #RECORD_TICKS} once its region runs with the stand-in sent (M9e). */
    private static void record(GameTestHelper helper, Kind kind, State state) {
        Live l = open(helper, kind, state.speed, 0);
        boolean big = kind == Kind.S4_LARGE;
        if (big) {
            forceLoaded(helper, l.ship(), true);
        }
        ServerLevel level = helper.getLevel();
        Box room = l.scene().rooms().get(0).inside();
        BlockPos middle = at(l, (room.x0() + room.x1()) / 2, room.y0(), (room.z0() + room.z1()) / 2);
        Vec3 feet = InstrumentReadings.worldPoint(level, Vec3.atCenterOf(middle)).add(0, -0.5, 0);
        String standIn = "m9e-" + kind.id;
        l.session().standIn(standIn, feet);
        Path dir;
        try {
            dir = Path.of(System.getProperty("meteodyne.shipRecordOutput", "build/m9e"))
                    .resolve((kind.id + "-" + state.id));
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        boolean[] done = {false};
        long[] from = {-1};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                l.session().stopRecording();
                l.session().removeStandIn(standIn);
                if (big) {
                    forceLoaded(helper, l.ship(), false);
                }
                close(helper, l);
            }
        };
        helper.onEachTick(() -> {
            if (!done[0]) {
                hold(helper, l.ship(), l.at());
            }
            if (!done[0] && helper.getTick() >= RECORD_TICKS + 3990) {
                cleanup.run();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> {
                    List<AirflowShipRegions.Region> rs = l.ships().regionsOf(l.ship());
                    helper.assertTrue(rs.size() == 1 && running(rs.get(0)) && rs.get(0).bodiesSent() == 1,
                            "waiting for the ship's one region to run with the stand-in sent: " + rs.size());
                })
                .thenExecute(() -> {
                    l.session().record(dir);
                    from[0] = helper.getTick();
                })
                .thenWaitUntil(() -> helper.assertTrue(helper.getTick() >= from[0] + RECORD_TICKS,
                        "recording " + kind.id + " " + state.id))
                .thenExecute(() -> {
                    try {
                        AirflowShipRegions.Region r = l.region();
                        helper.assertTrue(r.slot().failures() == 0, "the live region never failed: " + r.slot().failure());
                        l.session().stopRecording();
                        Path file = dir.resolve(dev.brights0ng.meteodyne.airflow.AirflowRecorder.BACKGROUND_FILE);
                        var dump = dev.brights0ng.meteodyne.airflow.AirflowBackgroundLog.read(file);
                        long bodies = dump.entries().stream().filter(e -> e.id() < 0
                                && e instanceof dev.brights0ng.meteodyne.airflow.AirflowBackgroundLog.Bodies).count();
                        var build = dump.entries().stream().filter(e -> e.id() < 0
                                && e instanceof dev.brights0ng.meteodyne.airflow.AirflowBackgroundLog.Region).findFirst()
                                .map(e -> (dev.brights0ng.meteodyne.airflow.AirflowBackgroundLog.Region) e).orElse(null);
                        helper.assertTrue(build != null && build.outside() != null,
                                "the ship's region is in the dump with its OUTSIDE mask");
                        long rows = Files.readAllLines(dir.resolve("regions.csv")).stream()
                                .filter(x -> x.contains("," + build.id() + ",") && x.contains(",SHIP,")).count();
                        helper.assertTrue(rows > 0, "regions.csv lists the ship's region under its negative id");
                        Meteodyne.LOGGER.info("M9e record {} {}: region {} ({}x{}x{}), wind sent {} m/s, {} records,"
                                        + " {} bodies sends, near {} gate {}: {}", kind.id, state.id, build.id(),
                                build.nx(), build.ny(), build.nz(), fmt(Math.hypot(build.weather().windX(),
                                        build.weather().windZ())), dump.entries().size(), bodies,
                                fmt(build.nearRadius()), fmt(build.farGate()), file);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    private static Path output() throws IOException {
        Path m9a = Path.of(System.getProperty("meteodyne.shipScenesOutput", "build/m9a"));
        Path dir = m9a.resolveSibling("m9b");
        Files.createDirectories(dir);
        return dir;
    }

    /** One scene in one flight state: AIRFLOW for 10 minutes of game time, then the report. */
    private static void report(GameTestHelper helper, Kind kind, State state) {
        double startX = state == State.TURNING ? state.speed * Math.cos(Math.toRadians(4.5)) : state.speed;
        double startZ = state == State.TURNING ? state.speed * Math.sin(Math.toRadians(4.5)) : 0;
        Live l = open(helper, kind, startX, startZ);
        int[][] roof = {null};
        JsonObject placed = new JsonObject();
        Runnable clearRoof = () -> {
            if (roof[0] != null) {
                int[] b = roof[0];
                for (int x = b[0]; x <= b[2]; x++) {
                    for (int z = b[1]; z <= b[3]; z++) {
                        helper.getLevel().setBlock(new BlockPos(x, b[4], z), Blocks.AIR.defaultBlockState(), 2);
                    }
                }
                roof[0] = null;
            }
        };
        whenRunning(helper, l, r -> {
            try {
                // The hangar roof once the ship is built: in its build tick its world bounds are still empty, and a
                // roof placed over them stood over the world origin, not the ship (M9b follow-up)
                if (state == State.HANGAR) {
                    placed.add("shipBoundsWhenRoofed", bounds(l.ship()));
                    roof[0] = hangar(helper, l.ship());
                }
                // The background stays the one the region was built at (the game test server's clock runs fast, and a
                // background moving under the run would read as rooms below it); the wind is the ship's own
                double[] a = l.ships().airNow(r);
                AirflowShipRun run = AirflowShipRun.of(r, a[1], a[2]);
                double t = run.background();
                double y0 = l.ship().boundingBox().minY();
                if (state == State.TURNING) {
                    for (int i = 0; i < TURN_SECONDS; i++) {
                        double angle = Math.toRadians(90.0 * (i + 0.5) / TURN_SECONDS);
                        WindSources.setOverride(WindColumn.uniform(state.speed * Math.cos(angle),
                                state.speed * Math.sin(angle)));
                        a = l.ships().airNow(r);
                        run.weather(t, a[1], a[2]).until(i + 1);
                    }
                    WindSources.setOverride(WindColumn.uniform(0, state.speed));
                    a = l.ships().airNow(r);
                    run.weather(t, a[1], a[2]);
                }
                run.until(SECONDS);
                Map<String, Double> rooms = new LinkedHashMap<>();
                for (Room room : l.scene().rooms()) {
                    rooms.put(room.name(), mean(run, l.ship(), room.inside()));
                }
                JsonObject json = new JsonObject();
                json.addProperty("scene", kind.id);
                json.addProperty("state", state.id);
                json.addProperty("engine", "AIRFLOW");
                json.addProperty("seconds", SECONDS);
                JsonObject roomJson = new JsonObject();
                rooms.forEach((k, v) -> roomJson.addProperty(k, round(v)));
                json.add("roomMeanOffsetC", roomJson);
                if (l.scene().hatchRoom() != null) {
                    json.addProperty("hatchMinusClosedC", round(rooms.get(l.scene().hatchRoom())
                            - rooms.get(l.scene().closedRoom())));
                }
                if (l.scene().hold() != null) {
                    json.addProperty("holdMeanC", round(rooms.get(l.scene().hold())));
                }
                JsonObject air = new JsonObject();
                air.addProperty("backgroundC", round(t));
                air.addProperty("shipMovedY", round(l.ship().boundingBox().minY() - y0));
                // Diagnostics (M9b follow-up): what shipAir itself reads now, before the cap; where the ship and the
                // hangar roof are; the ship's yaw
                var raw = dev.brights0ng.meteodyne.heat.world.HeatShips.get().shipAir(helper.getLevel(), l.ship(),
                        List.of(), AirflowShipRegions.NEAR);
                air.addProperty("rawWindX", round(raw.windX()));
                air.addProperty("rawWindZ", round(raw.windZ()));
                air.addProperty("roofed", raw.roofed());
                air.add("shipWorldBounds", bounds(l.ship()));
                org.joml.Vector3d euler = l.ship().logicalPose().orientation().getEulerAnglesYXZ(new org.joml.Vector3d());
                air.addProperty("yawDeg", round(Math.toDegrees(euler.y)));
                air.addProperty("pitchDeg", round(Math.toDegrees(euler.x)));
                air.addProperty("rollDeg", round(Math.toDegrees(euler.z)));
                WindColumn wind = WindSources.override();
                air.addProperty("overrideX", round(wind.surfaceX()));
                air.addProperty("overrideZ", round(wind.surfaceZ()));
                if (roof[0] != null) {
                    JsonArray extent = new JsonArray();
                    for (int v : roof[0]) {
                        extent.add(v);
                    }
                    placed.add("roofX0Z0X1Z1Y", extent);
                }
                if (placed.size() > 0) {
                    json.add("hangar", placed);
                }
                air.addProperty("windX", round(a[1]));
                air.addProperty("windZ", round(a[2]));
                json.add("shipAirAtEnd", air);
                JsonArray box = new JsonArray();
                for (int v : run.box()) {
                    box.add(v);
                }
                json.add("box", box);
                json.addProperty("boxes", run.boxes());
                json.addProperty("steps", run.steps());
                json.addProperty("stepMs", round(run.stepMs()));
                json.addProperty("residual", run.residual());
                json.addProperty("worstStepResidual", run.worstStepResidual());
                Path file = output().resolve("airflow-" + kind.id + "-" + state.id + ".json");
                Files.writeString(file, new GsonBuilder().setPrettyPrinting().serializeSpecialFloatingPointValues()
                        .create().toJson(json) + "\n");
                StringBuilder line = new StringBuilder();
                rooms.forEach((k, v) -> line.append(' ').append(k).append('=').append(fmt(v)));
                Meteodyne.LOGGER.info("M9b AIRFLOW {} {}:{} | wind {},{} | box {} | {} boxes, {} ms/step, residual {}",
                        kind.id, state.id, line, fmt(a[1]), fmt(a[2]), java.util.Arrays.toString(run.box()),
                        run.boxes(), fmt(run.stepMs()), run.residual());
            } catch (IOException e) {
                helper.fail("ship scene report: " + e);
            } finally {
                clearRoof.run();
            }
        });
    }

    /** The ship's world bounds: min x, y, z, max x, y, z. */
    private static JsonArray bounds(ServerSubLevel ship) {
        BoundingBox3dc b = ship.boundingBox();
        JsonArray out = new JsonArray();
        for (double v : new double[] {b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()}) {
            out.add(round(v));
        }
        return out;
    }

    /** A world roof over the whole ship (a hangar), 3 blocks above its top, as M9a builds it. */
    private static int[] hangar(GameTestHelper helper, ServerSubLevel ship) {
        BoundingBox3dc b = ship.boundingBox();
        int y = (int) Math.ceil(b.maxY()) + 3;
        int x0 = (int) Math.floor(b.minX()) - 2, z0 = (int) Math.floor(b.minZ()) - 2;
        int x1 = (int) Math.ceil(b.maxX()) + 2, z1 = (int) Math.ceil(b.maxZ()) + 2;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                helper.getLevel().setBlock(new BlockPos(x, y, z), Blocks.STONE.defaultBlockState(), 2);
            }
        }
        return new int[] {x0, z0, x1, z1, y};
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private AirflowShipSceneGameTests() {
    }
}
