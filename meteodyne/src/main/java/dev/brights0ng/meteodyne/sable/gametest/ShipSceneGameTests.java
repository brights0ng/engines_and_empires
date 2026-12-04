// Written by Claude (GreedyFluids M9a).
// Edited by Claude (M9a): S3's hold under S1's room A; its cheap test also checks room A's region.
// Edited by Claude (M9f): the cheap tests ported to AIRFLOW; LEGACY's reference runs dropped.
package dev.brights0ng.meteodyne.sable.gametest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import dev.brights0ng.meteodyne.Meteodyne;
import dev.brights0ng.meteodyne.airflow.AirflowCells;
import dev.brights0ng.meteodyne.airflow.AirflowPartialCount;
import dev.brights0ng.meteodyne.airflow.AirflowPartialCount.Entry;
import dev.brights0ng.meteodyne.airflow.AirflowPartialCount.Face;
import dev.brights0ng.meteodyne.airflow.AirflowPartialCount.Tally;
import dev.brights0ng.meteodyne.airflow.AirflowShapeRule;
import dev.brights0ng.meteodyne.airflow.AirflowRuntime;
import dev.brights0ng.meteodyne.airflow.AirflowShipRegions;
import dev.brights0ng.meteodyne.airflow.AirflowShipRun;
import dev.brights0ng.meteodyne.airflow.AirflowSources;
import dev.brights0ng.meteodyne.heat.scan.ScanFormat;
import dev.brights0ng.meteodyne.sable.gametest.ShipScenes.Box;
import dev.brights0ng.meteodyne.sable.gametest.ShipScenes.Kind;
import dev.brights0ng.meteodyne.sable.gametest.ShipScenes.Room;
import dev.brights0ng.meteodyne.sable.gametest.ShipScenes.Scene;
import dev.brights0ng.meteodyne.wind.WindSources;
import dev.brights0ng.paradynelib.gametest.GameTestStructures;
import dev.brights0ng.paradynelib.wind.WindColumn;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.ticket.SubLevelLoadingTicketType;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Container;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * GreedyFluids M9a: the test ships ({@link ShipScenes}). M9f moved the cheap tests to AIRFLOW and dropped LEGACY's
 * reference runs.
 * <ul>
 *   <li>Always on, one cheap test per scene: it builds, its AIRFLOW regions run, and each source warms the air beside
 *       it (S3: and its chest holds bread and its hatch is shut).</li>
 *   <li>Report-only, with {@code -Pmeteodyne.shipScenes} (a generator that makes nothing without it): d2, the partial
 *       blocks at air/solid faces
 *       ({@link AirflowPartialCount}) on the scenes ({@code d2-ships.txt}) and on the scanner snapshots in
 *       {@code -Pmeteodyne.shipScenesSnapshots} ({@code d2-snapshots.txt}). Reports go to
 *       {@code meteodyne.shipScenesOutput} (meteodyne's {@code build/m9a}). They pass once written.</li>
 * </ul>
 * Needs Sable: registered by {@code MeteodyneSable} only when Sable is loaded.
 */
@PrefixGameTestTemplate(false)
public final class ShipSceneGameTests {

    private static final String SCRATCH = GameTestStructures.EMPTY;
    private static final String TEMPLATE = Meteodyne.MODID + ":" + GameTestStructures.EMPTY;
    // ---- always on: each scene builds, and AIRFLOW warms its source rooms (M9f) ----

    /** Game time the offline copy steps before its source rooms are read, s. */
    private static final double WARM_SECONDS = 60;
    /** The least the warmest air beside each source rises in that time, C (M9f measured 18.95 to 37.38). */
    private static final double SOURCE_WARMS = 5;

    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "ship_scene_s1", timeoutTicks = 2000)
    public static void s1CabinAirshipBuildsAndWarmsItsSourceRoom(GameTestHelper helper) {
        cheap(helper, Kind.S1_CABIN);
    }

    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "ship_scene_s2", timeoutTicks = 2000)
    public static void s2EngineRoomBuildsAndWarmsItsSourceRoom(GameTestHelper helper) {
        cheap(helper, Kind.S2_ENGINE);
    }

    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "ship_scene_s3", timeoutTicks = 2000)
    public static void s3CargoHoldBuildsWithBreadAndAShutHatch(GameTestHelper helper) {
        cheap(helper, Kind.S3_HOLD);
    }

    @GameTest(templateNamespace = Meteodyne.MODID, template = SCRATCH, batch = "ship_scene_s4", timeoutTicks = 2000)
    public static void s4LargeShipBuildsAndWarmsItsSourceRooms(GameTestHelper helper) {
        cheap(helper, Kind.S4_LARGE);
    }

    /**
     * Ported by Claude (M9f, from M9a's LEGACY check): the scene builds, its ship's AIRFLOW regions run, and each
     * source warms the air beside it in a copy of the region holding it, stepped {@link #WARM_SECONDS} (S3: and its
     * chest holds bread and its hatch is shut). The ship is held still, and S4 loaded, as AirflowShipSceneGameTests hold theirs.
     */
    private static void cheap(GameTestHelper helper, Kind kind) {
        ServerLevel level = helper.getLevel();
        WindColumn before = WindSources.override();
        WindSources.setOverride(WindColumn.uniform(0, 0));
        AirflowShipRun.Session session = AirflowShipRun.start(level);
        Scene scene = ShipScenes.build(helper, kind);
        ServerSubLevel ship = scene.ship();
        session.ships().keepForTests(ship, true);
        ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        if (kind == Kind.S4_LARGE) { // held loaded, as the M9d tests hold it (its hull outruns the test cell's chunks)
            container.addForceLoadTicket(ship, SubLevelLoadingTicketType.COMMAND_FORCED, net.minecraft.util.Unit.INSTANCE);
        }
        org.joml.Vector3d at = new org.joml.Vector3d(ship.logicalPose().position());
        boolean[] done = {false};
        Runnable cleanup = () -> {
            if (!done[0]) {
                done[0] = true;
                if (kind == Kind.S4_LARGE) {
                    container.removeForceLoadTicket(ship, SubLevelLoadingTicketType.COMMAND_FORCED,
                            net.minecraft.util.Unit.INSTANCE);
                }
                session.ships().keepForTests(ship, false);
                ShipScenes.remove(helper, ship);
                session.stop();
                WindSources.setOverride(before);
            }
        };
        helper.onEachTick(() -> {
            if (!done[0] && !ship.isRemoved()) {
                container.physicsSystem().getPipeline().resetVelocity(ship);
                container.physicsSystem().getPhysicsHandle(ship).teleport(at, new org.joml.Quaterniond());
            }
            if (!done[0] && helper.getTick() >= 1990) {
                cleanup.run();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> {
                    List<AirflowShipRegions.Region> rs = session.ships().regionsOf(ship);
                    helper.assertTrue(!rs.isEmpty() && rs.stream().allMatch(ShipSceneGameTests::running),
                            "waiting for the ship's regions to run: " + rs.size());
                })
                .thenExecute(() -> {
                    try {
                        StringBuilder line = new StringBuilder();
                        for (BlockPos src : scene.sources()) {
                            BlockPos p = ShipScenes.plot(ship, src.getX(), src.getY(), src.getZ());
                            AirflowShipRegions.Region r = session.ships().regionAt(p.getX() + 0.5, p.getY() + 0.5,
                                    p.getZ() + 0.5);
                            helper.assertTrue(r != null && running(r),
                                    kind.id + ": AIRFLOW runs a region on its ship over the source at " + src);
                            AirflowShipRun run = AirflowShipRun.of(r, 0, 0).until(WARM_SECONDS);
                            double warm = Double.NEGATIVE_INFINITY;
                            for (Direction d : Direction.values()) {
                                BlockPos q = p.relative(d);
                                if (ShipScenes.isAir(ship, src.getX() + d.getStepX(), src.getY() + d.getStepY(),
                                        src.getZ() + d.getStepZ()) && r.contains(q.getX(), q.getY(), q.getZ())) {
                                    warm = Math.max(warm, run.t(q) - run.background());
                                }
                            }
                            line.append(' ').append(src.toShortString()).append('=').append(fmt(warm));
                            helper.assertTrue(warm > SOURCE_WARMS, kind.id + ": the source at " + src
                                    + " warms the air beside it in " + WARM_SECONDS + " s: " + warm);
                        }
                        if (kind == Kind.S3_HOLD) {
                            BlockPos h = ShipScenes.S3_HATCH;
                            BlockState hatch = ShipScenes.get(ship, h.getX(), h.getY(), h.getZ());
                            helper.assertTrue(hatch.getBlock() instanceof TrapDoorBlock && !hatch.getValue(TrapDoorBlock.OPEN),
                                    "s3-hold: the hatch is a shut trapdoor: " + hatch);
                            var be = ship.getPlot().getEmbeddedLevelAccessor().getBlockEntity(ShipScenes.S3_CHEST);
                            helper.assertTrue(be instanceof Container c && c.getItem(0).is(Items.BREAD),
                                    "s3-hold: the chest holds bread");
                        }
                        Meteodyne.LOGGER.info("M9f ship scene {}: built, {} source(s), {} region(s); warmest air beside each "
                                + "source after {} s:{}", kind.id, scene.sources().size(),
                                session.ships().regionsOf(ship).size(), WARM_SECONDS, line);
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    private static boolean running(AirflowShipRegions.Region r) {
        return r != null && r.slot() != null && r.slot().status() == AirflowRuntime.Status.RUNNING
                && r.slot().steps() >= 2 && !r.rebuilding();
    }

    // ---- report-only ----

    /** The report tests, with {@code -Pmeteodyne.shipScenes}; none without it. */
    @GameTestGenerator
    public static List<TestFunction> reports() {
        List<TestFunction> out = new ArrayList<>();
        if (System.getProperty("meteodyne.shipScenes") == null) {
            return out;
        }
        out.add(new TestFunction("ship_scene_report_d2", "shipscenegametests.d2", TEMPLATE, 2400, 0, true,
                ShipSceneGameTests::d2));
        return out;
    }

    private static Path output() throws IOException {
        Path dir = Path.of(System.getProperty("meteodyne.shipScenesOutput", "build/m9a"));
        Files.createDirectories(dir);
        return dir;
    }

    // ---- d2 ----

    /** d2 on the four scenes and on the scanner snapshots. */
    private static void d2(GameTestHelper helper) {
        try {
            List<String> ships = new ArrayList<>();
            ships.add("M9a d2: partial blocks (ScanFormat.classify PARTIAL) with both an AIR and a SOLID face neighbour by "
                    + "AirflowCells' codes, and what the rule made them. Cross-check: the air-redesign/cellcount "
                    + "branch's AirCellClassifier categories (its rules without its override tags).");
            Tally all = new Tally();
            // All four built first, so each has a plot of its own while it is read
            List<Scene> scenes = new ArrayList<>();
            try {
                for (Kind kind : Kind.values()) {
                    scenes.add(ShipScenes.build(helper, kind));
                }
                for (Scene scene : scenes) {
                    Kind kind = scene.kind();
                    Box box = scene.bounds().grow(1);
                    int unread = 0;
                    List<Entry> palette = new ArrayList<>();
                    Map<BlockState, Integer> ids = new LinkedHashMap<>();
                    int[] cells = new int[box.nx() * box.ny() * box.nz()];
                    for (int y = 0; y < box.ny(); y++) {
                        for (int z = 0; z < box.nz(); z++) {
                            for (int x = 0; x < box.nx(); x++) {
                                BlockState s;
                                try {
                                    s = ShipScenes.get(scene.ship(), box.x0() + x, box.y0() + y, box.z0() + z);
                                } catch (RuntimeException e) { // past the plot's loaded chunks or height
                                    if (unread++ == 0) {
                                        Meteodyne.LOGGER.info("M9a d2 {}: can't read {} (centre block {}): {}", kind.id,
                                                new BlockPos(box.x0() + x, box.y0() + y, box.z0() + z),
                                                scene.ship().getPlot().getCenterBlock(), e.toString());
                                    }
                                    s = Blocks.VOID_AIR.defaultBlockState();
                                }
                                Integer id = ids.get(s);
                                if (id == null) {
                                    id = palette.size();
                                    ids.put(s, id);
                                    palette.add(entry(s));
                                }
                                cells[(y * box.nz() + z) * box.nx() + x] = id;
                            }
                        }
                    }
                    Tally t = AirflowPartialCount.count(box.nx(), box.ny(), box.nz(), i -> cells[i], palette);
                    all.addAll(t);
                    ships.add("");
                    ships.addAll(t.report(kind.id + " (bounds + 1)", 20));
                    if (unread > 0) {
                        ships.add(unread + " cells unreadable (past the plot), counted as void air");
                    }
                }
            } finally {
                for (Scene scene : scenes) {
                    ShipScenes.remove(helper, scene.ship());
                }
            }
            ships.add("");
            ships.addAll(all.report("S1-S4 together", 25));
            Path out = output();
            Files.writeString(out.resolve("d2-ships.txt"), String.join("\n", ships) + "\n");
            Meteodyne.LOGGER.info("M9a d2 ships: {} partial, {} at air+solid", all.partials(), all.atBoth());

            List<String> snaps = new ArrayList<>();
            String dir = System.getProperty("meteodyne.shipScenesSnapshots");
            if (dir == null || dir.isBlank() || !Files.isDirectory(Path.of(dir.trim()))) {
                snaps.add("No snapshot folder (-Pmeteodyne.shipScenesSnapshots=<scans folder>): " + dir);
            } else {
                snaps.addAll(snapshots(helper.getLevel(), Path.of(dir.trim())));
            }
            Files.writeString(out.resolve("d2-snapshots.txt"), String.join("\n", snaps) + "\n");
            Meteodyne.LOGGER.info("M9a d2 snapshots: {}", snaps.isEmpty() ? "" : snaps.get(snaps.size() - 1));
        } catch (IOException e) {
            helper.fail("d2: " + e);
        }
        helper.succeed();
    }

    private static List<String> snapshots(ServerLevel level, Path folder) throws IOException {
        List<Path> files;
        try (var list = Files.list(folder)) {
            files = list.filter(f -> f.getFileName().toString().endsWith(".gfsnap")).sorted().toList();
        }
        HolderLookup<Block> blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
        List<String> out = new ArrayList<>();
        out.add("M9a d2 on the scanner snapshots in " + folder + " (each snapshot's whole box; #unloaded and #outside "
                + "cells are neither air nor solid; states this run can't parse keep the snapshot's class, result "
                + "\"unparsed\").");
        Tally all = new Tally();
        for (Path file : files) {
            ScanFormat.Snapshot s = ScanFormat.readSnapshot(file);
            List<Entry> palette = new ArrayList<>();
            for (int i = 0; i < s.palette().size(); i++) {
                ScanFormat.PaletteEntry p = s.palette().get(i);
                String block = p.state().split("\\[", 2)[0];
                if (i < 2) {
                    palette.add(new Entry(block, false, Face.OTHER, "", null));
                    continue;
                }
                try {
                    palette.add(entry(BlockStateParser.parseForBlock(blocks, p.state(), false).blockState()));
                } catch (CommandSyntaxException e) {
                    palette.add(new Entry(block, p.kind() == ScanFormat.PARTIAL, Face.OTHER, "unparsed", null));
                }
            }
            short[] cells = s.cells();
            Tally t = AirflowPartialCount.count(s.nx(), s.ny(), s.nz(), i -> Short.toUnsignedInt(cells[i]), palette);
            all.addAll(t);
            out.add("");
            out.addAll(t.report(s.label() + " (" + file.getFileName() + ", " + s.nx() + "x" + s.ny() + "x" + s.nz() + ")", 15));
        }
        out.add("");
        out.addAll(all.report(files.size() + " snapshots together", 25));
        return out;
    }

    /** A palette entry for a block state: the scanner's class, AirflowCells' kind and the rule that made it. */
    private static Entry entry(BlockState state) {
        boolean partial = ScanFormat.classify(state) == ScanFormat.PARTIAL;
        byte code = AirflowCells.code(state); // first: a new code makes a new table
        AirflowCells.Kind kind = AirflowCells.table().cell(code).kind();
        Face face = kind == AirflowCells.Kind.AIR ? Face.AIR : kind == AirflowCells.Kind.SOLID ? Face.SOLID : Face.OTHER;
        String block = ShipScenes.id(state);
        if (!partial) {
            return new Entry(block, false, face, "", null);
        }
        return new Entry(block, true, face, kind + " (" + rule(state) + ")", cellcount(state));
    }

    /** Which of AirflowCells' rules decided a partial block (its order). */
    private static String rule(BlockState state) {
        if (state.is(AirflowCells.AIRFLOW_SOLID)) return "airflow_solid tag";
        if (Double.isFinite(AirflowSources.wall(state))) return "fixed wall";
        if (!state.getFluidState().isEmpty()) return "fluid";
        if (state.is(AirflowCells.AIRFLOW_AIR)) return "airflow_air tag";
        List<double[]> boxes = new ArrayList<>();
        for (AABB b : state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
            boxes.add(new double[] {b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ});
        }
        return "shape " + String.format(Locale.ROOT, "%.2f", AirflowShapeRule.volume(boxes));
    }

    /**
     * The cross-check: the category {@code AirCellClassifier} on origin's {@code air-redesign/cellcount} branch gives
     * (its rules in its order, read with {@code git show}; its override tags left out, as none exist here).
     */
    private static String cellcount(BlockState state) {
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty() && (fluid.is(FluidTags.WATER) || fluid.is(FluidTags.LAVA))) return "FLUID";
        if (state.is(BlockTags.DOORS) || state.is(BlockTags.TRAPDOORS) || state.is(BlockTags.FENCE_GATES)) return "DOOR";
        Block block = state.getBlock();
        if (state.is(BlockTags.LEAVES) || block == Blocks.SCAFFOLDING || block == Blocks.COBWEB || block == Blocks.IRON_BARS) {
            return "PERMEABLE";
        }
        if (state.is(BlockTags.FENCES) || state.is(BlockTags.WALLS) || block == Blocks.GLASS_PANE
                || block instanceof StainedGlassPaneBlock || block instanceof ChainBlock) {
            return "THIN";
        }
        if (block instanceof SnowLayerBlock) {
            int layers = state.getValue(SnowLayerBlock.LAYERS);
            return layers <= 3 ? "AIR" : layers <= 7 ? "BOTTOM_HALF" : "SOLID";
        }
        VoxelShape raw = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (raw.isEmpty()) return "AIR";
        VoxelShape shape = Shapes.join(raw, Shapes.block(), BooleanOp.AND);
        if (shape.isEmpty()) return "AIR";
        if (!Shapes.joinIsNotEmpty(Shapes.block(), shape, BooleanOp.ONLY_FIRST)) return "SOLID";
        double eps = 1e-9;
        if (shape.max(Direction.Axis.Y) <= 0.5 + eps) return "BOTTOM_HALF";
        if (shape.min(Direction.Axis.Y) >= 0.5 - eps) return "TOP_HALF";
        double[] sums = new double[2];
        shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
            double v = (x1 - x0) * (y1 - y0) * (z1 - z0);
            sums[0] += v;
            sums[1] += v * (y0 + y1) / 2;
        });
        double volume = sums[0];
        if (volume >= 0.75 - eps) return "SOLID (volume)";
        if (volume <= 0.25 + eps) return "AIR (volume)";
        return (sums[1] / volume < 0.5 ? "BOTTOM_HALF" : "TOP_HALF") + " (volume)";
    }

    private static double round(double v) {
        return Double.isFinite(v) ? Math.round(v * 1000) / 1000.0 : v;
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private ShipSceneGameTests() {
    }
}
