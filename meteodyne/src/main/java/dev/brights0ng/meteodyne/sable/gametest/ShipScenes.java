// Written by Claude (GreedyFluids M9a). The spawn, set, plot and remove helpers follow HeatShipGameTests' pattern.
// Edited by Claude (M9a): S3's hold moved under S1's heated room A (Bright, 2026-12-02).
package dev.brights0ng.meteodyne.sable.gametest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.joml.Vector2i;

import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;

/**
 * GreedyFluids M9a: test ships built in a Sable sub-level's plot, for the LEGACY reference readings and, in part b,
 * AIRFLOW on ships. Hulls use the partial blocks real builds use (slabs, stairs, trapdoors, fences on the deck rails,
 * glass panes, set with their connections as a player's placing would leave them); heat sources are lit furnaces
 * (Meteodyne's own {@code heat_power} map, so they work in the bare runs too).
 *
 * <p>Coordinates are relative to the plot's centre block, deck at y 0 unless a scene says otherwise. Each scene keeps
 * its rooms (inside boxes), its sources and its bounds.
 *
 * <ul>
 *   <li>S1 cabin airship: a plank deck, two 5×3×5 rooms sharing a wall with a shut oak door, a stair-and-slab roof,
 *       pane windows, a lit furnace in room A, open deck around them.</li>
 *   <li>S2 engine room: a 5×3×5 stone-brick room with a lit furnace sharing one wall with a 5×3×5 plank cabin; an open
 *       trapdoor hatch in the engine room's roof onto the deck.</li>
 *   <li>S3 cargo hold: S1, with a 7×3×7 hold under the deck directly beneath its heated room A (Bright,
 *       2026-12-02), chests and barrels holding bread, a shut trapdoor hatch in the deck (room A's floor).</li>
 *   <li>S4 large ship: an 80×16 hull 12 high (a closed space below the deck), three cabins along the deck, lit
 *       furnaces in the end two.</li>
 * </ul>
 * Game-test code only (left out of the release jar with the game tests).
 */
public final class ShipScenes {

    /** How high over the test cell the ship is spawned (as HeatShipGameTests). */
    static final int HIGH = 60;
    /** Every scene's bounds and one block more: cleared before a scene is built. */
    private static final Box CLEAR = new Box(-41, -5, -9, 40, 12, 8);

    /** An inclusive box, relative to the plot's centre block. */
    public record Box(int x0, int y0, int z0, int x1, int y1, int z1) {
        public boolean contains(int x, int y, int z) {
            return x >= x0 && x <= x1 && y >= y0 && y <= y1 && z >= z0 && z <= z1;
        }

        public Box grow(int n) {
            return new Box(x0 - n, y0 - n, z0 - n, x1 + n, y1 + n, z1 + n);
        }

        public int nx() {
            return x1 - x0 + 1;
        }

        public int ny() {
            return y1 - y0 + 1;
        }

        public int nz() {
            return z1 - z0 + 1;
        }
    }

    /** A room: its name and the box inside its walls. */
    public record Room(String name, Box inside) {
    }

    /** The scenes. */
    public enum Kind {
        S1_CABIN("s1-cabin"),
        S2_ENGINE("s2-engine"),
        S3_HOLD("s3-hold"),
        S4_LARGE("s4-large");

        public final String id;

        Kind(String id) {
            this.id = id;
        }
    }

    /**
     * A built scene: its ship, its rooms, its sources (relative positions) and the bounds of what was built.
     * {@code hatchRoom} and {@code closedRoom} name S2's pair (null elsewhere); {@code hold} S3's hold.
     */
    public record Scene(Kind kind, ServerSubLevel ship, List<Room> rooms, List<BlockPos> sources, Box bounds,
                        String hatchRoom, String closedRoom, String hold) {
        public Room room(String name) {
            for (Room r : rooms) {
                if (r.name().equals(name)) {
                    return r;
                }
            }
            return null;
        }
    }

    // ---- blocks ----

    private static final BlockState PLANKS = Blocks.OAK_PLANKS.defaultBlockState();
    private static final BlockState BRICKS = Blocks.STONE_BRICKS.defaultBlockState();
    private static final BlockState SLAB = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);

    private static BlockState stairs(Direction facing) {
        return Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, facing).setValue(StairBlock.HALF, Half.BOTTOM);
    }

    private static BlockState furnace(Direction facing) {
        return Blocks.FURNACE.defaultBlockState().setValue(AbstractFurnaceBlock.FACING, facing)
                .setValue(AbstractFurnaceBlock.LIT, true);
    }

    /** A trapdoor laid in a roof or deck (top half, flush with its top). */
    private static BlockState hatch(boolean open) {
        return Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.FACING, Direction.NORTH)
                .setValue(TrapDoorBlock.HALF, Half.TOP).setValue(TrapDoorBlock.OPEN, open);
    }

    /** A glass pane in a wall running along x (connected east and west) or along z (north and south). */
    private static BlockState pane(boolean alongX) {
        return Blocks.GLASS_PANE.defaultBlockState()
                .setValue(CrossCollisionBlock.EAST, alongX).setValue(CrossCollisionBlock.WEST, alongX)
                .setValue(CrossCollisionBlock.NORTH, !alongX).setValue(CrossCollisionBlock.SOUTH, !alongX);
    }

    // ---- ships (HeatShipGameTests' pattern) ----

    /** An empty ship over the cell; blocks are set in its grid around its centre block. */
    static ServerSubLevel spawn(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        Pose3d pose = new Pose3d();
        pose.position().set(origin.getX() + 3.5, origin.getY() + HIGH, origin.getZ() + 3.5);
        SubLevel ship = container.allocateNewSubLevel(pose);
        LevelPlot plot = ship.getPlot();
        plot.newEmptyChunk(plot.getCenterChunk());
        return (ServerSubLevel) ship;
    }

    /** Adds the empty plot chunks {@code box} needs past the centre chunk. */
    private static void chunks(ServerSubLevel ship, Box box) {
        LevelPlot plot = ship.getPlot();
        Set<Long> have = new HashSet<>();
        have.add(plot.getCenterChunk().toLong());
        ChunkPos lo = new ChunkPos(plot(ship, box.x0(), 0, box.z0()));
        ChunkPos hi = new ChunkPos(plot(ship, box.x1(), 0, box.z1()));
        for (int cx = lo.x; cx <= hi.x; cx++) {
            for (int cz = lo.z; cz <= hi.z; cz++) {
                ChunkPos c = new ChunkPos(cx, cz);
                if (have.add(c.toLong())) {
                    plot.newEmptyChunk(c);
                }
            }
        }
    }

    static void set(ServerSubLevel ship, int x, int y, int z, BlockState state) {
        ship.getPlot().getEmbeddedLevelAccessor().setBlock(new BlockPos(x, y, z), state, 3);
    }

    static BlockState get(ServerSubLevel ship, int x, int y, int z) {
        return ship.getPlot().getEmbeddedLevelAccessor().getBlockState(new BlockPos(x, y, z));
    }

    /** A plot block (in the ship's own grid) at a position relative to its centre block. */
    static BlockPos plot(ServerSubLevel ship, int x, int y, int z) {
        return ship.getPlot().getCenterBlock().offset(x, y, z);
    }

    static void remove(GameTestHelper helper, ServerSubLevel ship) {
        ServerSubLevelContainer container = SubLevelContainer.getContainer(helper.getLevel());
        LevelPlot plot = ship.getPlot();
        Vector2i origin = container.getOrigin();
        container.removeSubLevel(plot.plotPos.x - origin.x, plot.plotPos.z - origin.y, SubLevelRemovalReason.REMOVED);
    }

    private static void fill(ServerSubLevel ship, Box b, BlockState state) {
        for (int y = b.y0(); y <= b.y1(); y++) {
            for (int z = b.z0(); z <= b.z1(); z++) {
                for (int x = b.x0(); x <= b.x1(); x++) {
                    set(ship, x, y, z, state);
                }
            }
        }
    }

    /** The walls around {@code inside} (one block thick, its own height), corners included. */
    private static void walls(ServerSubLevel ship, Box inside, BlockState state) {
        for (int y = inside.y0(); y <= inside.y1(); y++) {
            for (int x = inside.x0() - 1; x <= inside.x1() + 1; x++) {
                set(ship, x, y, inside.z0() - 1, state);
                set(ship, x, y, inside.z1() + 1, state);
            }
            for (int z = inside.z0(); z <= inside.z1(); z++) {
                set(ship, inside.x0() - 1, y, z, state);
                set(ship, inside.x1() + 1, y, z, state);
            }
        }
    }

    /**
     * A roof one block over {@code inside}: oak stairs around the edge (facing out, as eaves) and bottom slabs inside;
     * edges listed in {@code eaves} (N, S, E, W) get stairs, the rest slabs.
     */
    private static void roof(ServerSubLevel ship, Box inside, String eaves) {
        int y = inside.y1() + 1;
        int x0 = inside.x0() - 1, x1 = inside.x1() + 1, z0 = inside.z0() - 1, z1 = inside.z1() + 1;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                BlockState s = SLAB;
                if (z == z0 && eaves.contains("N")) s = stairs(Direction.SOUTH);
                else if (z == z1 && eaves.contains("S")) s = stairs(Direction.NORTH);
                else if (x == x1 && eaves.contains("E")) s = stairs(Direction.WEST);
                else if (x == x0 && eaves.contains("W")) s = stairs(Direction.EAST);
                set(ship, x, y, z, s);
            }
        }
    }

    /** A fence rail around the deck's edge at height {@code y}, each post joined to its neighbours along the edge. */
    private static void rail(ServerSubLevel ship, int x0, int x1, int z0, int z1, int y) {
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                boolean edgeX = z == z0 || z == z1, edgeZ = x == x0 || x == x1;
                if (!edgeX && !edgeZ) {
                    continue;
                }
                boolean west = edgeX && x > x0, east = edgeX && x < x1;
                boolean north = edgeZ && z > z0, south = edgeZ && z < z1;
                set(ship, x, y, z, Blocks.OAK_FENCE.defaultBlockState().setValue(CrossCollisionBlock.WEST, west)
                        .setValue(CrossCollisionBlock.EAST, east).setValue(CrossCollisionBlock.NORTH, north)
                        .setValue(CrossCollisionBlock.SOUTH, south));
            }
        }
    }

    /** A shut oak door in a wall running along z, at (x, y..y+1, z), facing east. */
    private static void door(ServerSubLevel ship, int x, int y, int z) {
        BlockState d = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.EAST)
                .setValue(DoorBlock.HINGE, DoorHingeSide.LEFT).setValue(DoorBlock.OPEN, false);
        set(ship, x, y, z, d.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        set(ship, x, y + 1, z, d.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
    }

    /** Bread in the container at (x, y, z), if it has one. */
    private static void bread(ServerSubLevel ship, int x, int y, int z) {
        BlockEntity be = ship.getPlot().getEmbeddedLevelAccessor().getBlockEntity(new BlockPos(x, y, z));
        if (be instanceof Container c) {
            for (int i = 0; i < Math.min(9, c.getContainerSize()); i++) {
                c.setItem(i, new ItemStack(Items.BREAD, 16));
            }
            c.setChanged();
        }
    }

    // ---- scenes ----

    /** Spawns and builds {@code kind} over the test cell. */
    public static Scene build(GameTestHelper helper, Kind kind) {
        ServerSubLevel ship = spawn(helper);
        // Every scene's chunks, then cleared (a plot handed out again must not keep an earlier scene's blocks)
        chunks(ship, CLEAR);
        fill(ship, CLEAR, Blocks.AIR.defaultBlockState());
        Scene s = switch (kind) {
            case S1_CABIN -> s1(ship);
            case S2_ENGINE -> s2(ship);
            case S3_HOLD -> s3(ship);
            case S4_LARGE -> s4(ship);
        };
        ship.updateLastPose();
        return s;
    }

    /**
     * S1: a 17×11 plank deck (the brief's 13×9 leaves no open deck around two 5×3×5 rooms side by side), two rooms
     * sharing a wall at x 0 with a shut door, pane windows, a stair-and-slab roof, a lit furnace in room A.
     */
    private static Scene s1(ServerSubLevel ship) {
        Box bounds = new Box(-8, 0, -5, 8, 4, 5);
        fill(ship, new Box(-8, 0, -5, 8, 0, 5), PLANKS);
        rail(ship, -8, 8, -5, 5, 1);
        Box a = new Box(-5, 1, -2, -1, 3, 2), b = new Box(1, 1, -2, 5, 3, 2);
        walls(ship, a, PLANKS);
        walls(ship, b, PLANKS);
        roof(ship, new Box(-5, 1, -2, 5, 3, 2), "NSEW");
        door(ship, 0, 1, 0);
        set(ship, -6, 2, 0, pane(false));
        set(ship, -3, 2, -3, pane(true));
        set(ship, -3, 2, 3, pane(true));
        set(ship, 6, 2, 0, pane(false));
        set(ship, 3, 2, -3, pane(true));
        set(ship, 3, 2, 3, pane(true));
        BlockPos fire = new BlockPos(-5, 1, -2);
        set(ship, fire.getX(), fire.getY(), fire.getZ(), furnace(Direction.EAST));
        return new Scene(Kind.S1_CABIN, ship, List.of(new Room("roomA", a), new Room("roomB", b)), List.of(fire),
                bounds, null, null, null);
    }

    /**
     * S2: an engine room (stone bricks, lit furnace, open trapdoor hatch in its roof) sharing its east wall with a
     * plank cabin (shut; pane windows; stair-and-slab roof), on a railed plank deck.
     */
    private static Scene s2(ServerSubLevel ship) {
        Box bounds = new Box(-8, 0, -5, 8, 4, 5);
        fill(ship, new Box(-8, 0, -5, 8, 0, 5), PLANKS);
        rail(ship, -8, 8, -5, 5, 1);
        Box engine = new Box(-5, 1, -2, -1, 3, 2), cabin = new Box(1, 1, -2, 5, 3, 2);
        walls(ship, cabin, PLANKS);
        walls(ship, engine, BRICKS); // the shared wall at x 0 is stone brick
        fill(ship, new Box(-6, 4, -3, 0, 4, 3), BRICKS);
        set(ship, -3, 4, 0, hatch(true));
        // The cabin's roof from x 1 (the shared wall's top is the engine room's): eaves on its open sides
        int y = 4;
        for (int x = 1; x <= 6; x++) {
            for (int z = -3; z <= 3; z++) {
                BlockState s = z == -3 ? stairs(Direction.SOUTH) : z == 3 ? stairs(Direction.NORTH)
                        : x == 6 ? stairs(Direction.WEST) : SLAB;
                set(ship, x, y, z, s);
            }
        }
        set(ship, 6, 2, 0, pane(false));
        set(ship, 3, 2, -3, pane(true));
        set(ship, 3, 2, 3, pane(true));
        BlockPos fire = new BlockPos(-5, 1, -2);
        set(ship, fire.getX(), fire.getY(), fire.getZ(), furnace(Direction.EAST));
        return new Scene(Kind.S2_ENGINE, ship, List.of(new Room("engine", engine), new Room("cabin", cabin)),
                List.of(fire), bounds, "engine", "cabin", null);
    }

    /** S3's shut hatch, in the deck under room A, and one of its chests (relative positions). */
    public static final BlockPos S3_HATCH = new BlockPos(-2, 0, 1), S3_CHEST = new BlockPos(-6, -3, -3);

    /**
     * S3: S1 (deck, rooms, furnace in room A) with a 7×3×7 plank hold under the deck directly beneath room A (centred
     * on it: x -6..0, z -3..3), chests and barrels of bread, a shut trapdoor hatch in the deck, which is room A's floor
     * there (the hold lies wholly under room A's footprint).
     */
    private static Scene s3(ServerSubLevel ship) {
        Scene top = s1(ship);
        Box bounds = new Box(-8, -4, -5, 8, 4, 5);
        Box hold = new Box(-6, -3, -3, 0, -1, 3);
        fill(ship, new Box(-7, -4, -4, 1, -4, 4), PLANKS);
        walls(ship, hold, PLANKS);
        set(ship, S3_HATCH.getX(), S3_HATCH.getY(), S3_HATCH.getZ(), hatch(false));
        int[][] chests = {{-6, -3, -3}, {-6, -3, 3}, {-6, -3, 0}};
        for (int[] c : chests) {
            set(ship, c[0], c[1], c[2], Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.EAST));
            bread(ship, c[0], c[1], c[2]);
        }
        int[][] barrels = {{0, -3, -3}, {0, -3, 3}, {0, -2, -3}, {0, -3, 0}};
        for (int[] c : barrels) {
            set(ship, c[0], c[1], c[2], Blocks.BARREL.defaultBlockState().setValue(BarrelBlock.FACING, Direction.UP));
            bread(ship, c[0], c[1], c[2]);
        }
        List<Room> rooms = new ArrayList<>(top.rooms());
        rooms.add(new Room("hold", hold));
        return new Scene(Kind.S3_HOLD, ship, List.copyOf(rooms), top.sources(), bounds, null, null, "hold");
    }

    /**
     * S4: an 80×16 plank hull (x -40..39, z -8..7), bottom at y 0, sides to y 6, deck at y 7 over a closed space,
     * railed; three 5×3×5 cabins on the deck at x -28, 0 and 28 (pane windows, stair-and-slab roofs to y 11), lit
     * furnaces in the end two.
     */
    private static Scene s4(ServerSubLevel ship) {
        Box bounds = new Box(-40, 0, -8, 39, 11, 7);
        Box below = new Box(-39, 1, -7, 38, 6, 6);
        fill(ship, new Box(-40, 0, -8, 39, 0, 7), PLANKS);
        walls(ship, below, PLANKS);
        fill(ship, new Box(-40, 7, -8, 39, 7, 7), PLANKS);
        rail(ship, -40, 39, -8, 7, 8);
        List<Room> rooms = new ArrayList<>();
        List<BlockPos> sources = new ArrayList<>();
        int[] centres = {-28, 0, 28};
        String[] names = {"cabinWest", "cabinMid", "cabinEast"};
        for (int i = 0; i < 3; i++) {
            int cx = centres[i];
            Box in = new Box(cx - 2, 8, -2, cx + 2, 10, 2);
            walls(ship, in, PLANKS);
            roof(ship, in, "NSEW");
            set(ship, cx - 3, 9, 0, pane(false));
            set(ship, cx + 3, 9, 0, pane(false));
            set(ship, cx, 9, -3, pane(true));
            set(ship, cx, 9, 3, pane(true));
            rooms.add(new Room(names[i], in));
            if (i != 1) {
                BlockPos fire = new BlockPos(cx - 2, 8, -2);
                set(ship, fire.getX(), fire.getY(), fire.getZ(), furnace(Direction.EAST));
                sources.add(fire);
            }
        }
        rooms.add(new Room("belowDeck", below));
        return new Scene(Kind.S4_LARGE, ship, List.copyOf(rooms), List.copyOf(sources), bounds, null, null, null);
    }

    /** Whether the block at a relative position is air (for room means over air cells). */
    static boolean isAir(ServerSubLevel ship, int x, int y, int z) {
        return get(ship, x, y, z).isAir();
    }

    /** The block id of a state. */
    static String id(BlockState state) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private ShipScenes() {
    }
}
