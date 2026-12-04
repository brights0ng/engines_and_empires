// Edited by Claude: ShipAir moved here from the legacy heat world, which went with LEGACY (M9f).
// Edited by Claude: ships, plotBounds (a ship's air region, M9b); watchRemovals, plotChunks (its saves, M9d); gone
// (M9d).
package dev.brights0ng.meteodyne.heat.world;

import java.util.List;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * What the heat simulation asks about ships (8f-5: a ship's rooms warm and cool like the world's, in its own grid).
 * Sable is optional to Meteodyne (split step 2c): a ship is an opaque handle here (Sable's sub-level, compared by
 * identity), and {@link #NONE} (no ships) answers until {@code MeteodyneSable} registers the Sable-backed one, only
 * when Sable is loaded.
 */
public interface HeatShips {

    /** No Sable: no ships. */
    HeatShips NONE = new HeatShips() {
    };

    /** The registered answer, or {@link #NONE}. */
    static HeatShips get() {
        return Holder.ships;
    }

    /** Sets the answer (Meteodyne's setup, when Sable is loaded). */
    static void use(HeatShips ships) {
        Holder.ships = ships;
    }

    /** Adds the middle of every ship in the level (each ship is an anchor of its own). */
    default void addCentres(ServerLevel level, List<Vec3> out) {
    }

    /** Adds every loaded chunk of every ship in the level, as {@code ChunkPos} longs. */
    default void addLoadedChunks(ServerLevel level, LongSet out) {
    }

    /** The ship (not removed) whose plot holds chunk ({@code cx}, {@code cz}), or null for the world. */
    default Object containing(Level level, int cx, int cz) {
        return null;
    }

    /** The ship (not removed) whose plot holds {@code pos}, or null for the world or a plot with no ship. */
    default Object shipAt(Level level, BlockPos pos) {
        return null;
    }

    /**
     * {@code box} (a region's {@code minX, minY, minZ, maxX, maxY, maxZ}) cut to the ship's plot (its whole reserved
     * grid), or null if too little is left.
     */
    default int[] clipToPlot(int[] box, Object ship) {
        return box;
    }

    /** Every ship (not removed) in the level. Added by Claude (M9b). */
    default List<Object> ships(ServerLevel level) {
        return List.of();
    }

    /**
     * The ship's blocks' bounds in its plot, inclusive {@code minX, minY, minZ, maxX, maxY, maxZ}, or null if it has
     * none. Added by Claude (M9b).
     */
    default int[] plotBounds(Object ship) {
        throw new IllegalArgumentException("not a ship: " + ship);
    }

    /**
     * Calls {@code removed} (on the server thread) with each ship of {@code level} about to be removed for good
     * (disassembled, landed, deleted), while its plot chunks are still there; not one unloaded. One callback per level:
     * a later call replaces it, and null stops it. Added by Claude (M9d).
     */
    default void watchRemovals(ServerLevel level, java.util.function.Consumer<Object> removed) {
    }

    /**
     * Whether the ship is gone from its level (removed or unloaded): what is read of it now is stale. Added by Claude
     * (M9d).
     */
    default boolean gone(Object ship) {
        return false;
    }

    /** The ship's plot chunks that are loaded. Added by Claude (M9d). */
    default List<net.minecraft.world.level.chunk.LevelChunk> plotChunks(Object ship) {
        return List.of();
    }

    /** Where the ship is in the world: its bounds. */
    default AABB worldBounds(Object ship) {
        throw new IllegalArgumentException("not a ship: " + ship);
    }

    /**
     * Whether {@code pos} (a player's position, world blocks) is aboard a ship: inside a ship's world bounds grown by
     * {@code margin} blocks. Added by Claude for GreedyFluids M7b b3 (no air window while aboard).
     */
    default boolean aboard(ServerLevel level, Vec3 pos, double margin) {
        return false;
    }

    /**
     * What the ship's regions take from where it is now: the outside air at its world centre, the wind against it in
     * its own frame, whether a hangar roofs it, and whether one of {@code people} is within {@code near} blocks.
     */
    default ShipAir shipAir(ServerLevel level, Object ship, List<Vec3> people, double near) {
        throw new IllegalArgumentException("not a ship: " + ship);
    }

    /** Where the registered answer is kept. */
    final class Holder {
        private static volatile HeatShips ships = NONE;

        private Holder() {
        }
    }

    /**
     * What a ship's regions take from where the ship is: the outside air at its world centre, the wind against it in
     * its own frame, whether a hangar roofs it, and whether a person is near. (Moved by Claude from the legacy heat world, M9f.)
     *
     * @param windX the wind over the ship, m/s, along its plot x (the world's wind at its height, less its own
     *              motion, cut by world blocks around it, turned into its frame)
     * @param roofed whether world blocks cover most of its top (a hangar): its open-sky cells act indoors
     */
    record ShipAir(Vec3 worldCentre, double windX, double windZ, boolean roofed, boolean near) {
    }
}
